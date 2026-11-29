package io.github.lyzio.ajnav.core.obd

/** A command was refused by [ReadOnlyObdGuard]. It was never sent. */
class BlockedCommandException(val command: String, reason: String) :
    SecurityException("Blocked OBD command \"$command\": $reason")

/**
 * The read-only, minimal whitelist (design §4.3 B, principle 3). Everything not explicitly
 * allowed is blocked. A command passes only if BOTH are true:
 *
 * 1. its shape is allowed: one of the fixed adapter setup commands, an adapter address
 *    command (ATSH/ATCP/ATFCSH/ATCRA) with a plain hex value, or a read with service
 *    `01` (live data) or `22` (ReadDataByIdentifier) and nothing else; and
 * 2. it is exactly one of the commands the active car profile declares.
 *
 * DTC services (03/07/19), VIN (09), the 12 V reading (ATRV), session control, resets, security
 * access, writes, routines and flashing are refused by name as well, as a second check.
 *
 * Lock 1: the only senders ([GuardedAdapterLink.send] and the Bluetooth manager) call
 * [validateOrThrow] immediately before writing. Lock 2: the tests in this module break the build
 * if any of these rules can be bypassed.
 */
class ReadOnlyObdGuard private constructor(
    /** The exact commands (normalised) this guard lets through. */
    val allowed: Set<String>,
) {
    /** Returns the command as it goes on the wire (upper case, no spaces) or throws. */
    fun validateOrThrow(command: String): String {
        val normalised = normalise(command)
        shapeProblem(normalised)?.let { throw BlockedCommandException(command, it) }
        if (normalised !in allowed) throw BlockedCommandException(command, "not declared by the active car profile")
        return normalised
    }

    /**
     * Passive listening (design v1.5.9, D44): the adapter's monitor mode [LISTEN_COMMAND] only
     * records traffic already on the car's network and sends nothing to the car. It is allowed
     * here and nowhere else: [validateOrThrow] always refuses it, so it can't appear in polling.
     */
    fun validateListenOrThrow(command: String): String {
        val normalised = normalise(command)
        if (normalised != LISTEN_COMMAND) throw BlockedCommandException(command, "only $LISTEN_COMMAND may be used for listening")
        return normalised
    }

    fun isAllowed(command: String): Boolean = try {
        validateOrThrow(command)
        true
    } catch (e: BlockedCommandException) {
        false
    }

    companion object {
        /** Adapter monitor mode: listen only, no requests to the car (D44). Never valid in [validateOrThrow]. */
        const val LISTEN_COMMAND = "ATMA"

        /** Services that must never be sent (design §4.3 B, lock 2 list). */
        val BLOCKED_SERVICES: Set<String> = setOf(
            "03", "07", "19", // fault codes (DTC) – out of scope
            "09", // VIN / vehicle info – out of scope
            "04", "14", // clear fault codes
            "10", // diagnostic session control (the app always stays in the default session)
            "11", // ECU reset
            "27", // security access
            "2E", "3D", // write data / memory
            "2F", "31", // IO / routine control
            "34", "36", "37", // flashing
        )

        /** Adapter commands that are explicitly out of scope. */
        val BLOCKED_AT: Set<String> = setOf("ATRV")

        /** Read services the app may use. */
        val READ_SERVICES: Set<String> = setOf("01", "22")

        /** Fixed adapter setup commands (no parameters). */
        val FIXED_AT: Set<String> = setOf(
            "ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATH1", "ATSP6", "ATSP7",
        )

        /** Adapter address commands; the value must still be declared by the profile. */
        private val ADDRESS_AT: List<Regex> = listOf(
            Regex("ATSH[0-9A-F]{3}"),
            Regex("ATSH[0-9A-F]{6}"),
            Regex("ATCP[0-9A-F]{2}"),
            Regex("ATFCSH[0-9A-F]{3}"),
            Regex("ATFCSH[0-9A-F]{8}"),
            Regex("ATCRA[0-9A-F]{3}"),
            Regex("ATCRA[0-9A-F]{8}"),
        )

        private val RAW_CHARS = Regex("[0-9A-Za-z ]{1,32}")
        private val HEX = Regex("[0-9A-F]+")

        /** Builds the guard for one car profile. Throws if the profile declares anything not allowed. */
        fun forProfile(profile: VehiclePidProfile): ReadOnlyObdGuard {
            val all = profile.codeVariants.flatMap { v -> v.setupCommands + v.listenSetup + v.reads.map { it.command } }
            val normalised = all.map { cmd ->
                val n = normalise(cmd)
                shapeProblem(n)?.let {
                    throw IllegalStateException("Car profile ${profile.profileId} declares a forbidden command \"$cmd\": $it")
                }
                n
            }
            return ReadOnlyObdGuard(normalised.toSet())
        }

        /** Upper case without spaces. Anything that isn't a letter, digit or space can't be normalised. */
        fun normalise(command: String): String {
            if (!RAW_CHARS.matches(command)) return INVALID
            return command.replace(" ", "").uppercase()
        }

        /** Why [n] (normalised) is not an allowed shape, or null if the shape is fine. */
        fun shapeProblem(n: String): String? {
            if (n == INVALID || n.isEmpty()) return "only letters, digits and spaces, at most 32 characters"
            if (n.startsWith("AT")) {
                if (n in BLOCKED_AT) return "${n} is out of scope"
                if (n in FIXED_AT) return null
                if (ADDRESS_AT.any { it.matches(n) }) return null
                return "not an allowed adapter setup command"
            }
            if (n.startsWith("ST")) return "STN commands are not allowed"
            if (!HEX.matches(n) || n.length % 2 != 0) return "a car command must be whole hex bytes"
            val service = n.substring(0, 2)
            if (service in BLOCKED_SERVICES) return "service $service is blocked"
            if (service !in READ_SERVICES) return "service $service is not a read service"
            return when (service) {
                "01" -> if (n.length == 4) null else "service 01 takes exactly one PID byte"
                "22" -> when {
                    n.length != 6 -> "service 22 takes exactly one 2-byte identifier"
                    n.substring(2).toInt(16) in IDENTIFICATION_DIDS -> "identifier ${n.substring(2)} reads ECU/vehicle identity (VIN), out of scope"
                    else -> null
                }
                else -> "not allowed"
            }
        }

        /** UDS identification identifiers (VIN F190, part numbers, serials): never read. */
        val IDENTIFICATION_DIDS: IntRange = 0xF180..0xF19F

        private const val INVALID = "\u0000"
    }
}
