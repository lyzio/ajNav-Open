package io.github.lyzio.ajnav.core.obd

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Live battery values from one polling round (design §4.1 VehicleState, OBD part). */
data class VehicleTelemetry(
    val socPercent: Float? = null,
    val batteryTempC: Float? = null,
    val hvVoltage: Float? = null,
    /** Positive = energy taken from the battery, negative = charging or regenerating. */
    val hvCurrentA: Float? = null,
    val timeMs: Long = 0,
) {
    /** Battery power in kW (positive = using energy). Needs voltage and current from the same round. */
    val powerKw: Float? get() = if (hvVoltage != null && hvCurrentA != null) hvVoltage * hvCurrentA / 1000f else null
}

/** One code that answered during the first-connection check. */
data class FoundCode(val command: ObdCommand, val value: Float?, val rawData: String)

/** What the first-connection check found (lock 3). */
sealed interface CheckOutcome {
    /** The check went through; [variant] answered. Nothing is polled until the user taps once. */
    data class Passed(
        val variant: CodeVariant,
        val found: Map<Measurement, FoundCode>,
        val missing: List<Measurement>,
    ) : CheckOutcome {
        fun toSetup(profileId: String) = SavedSetup(profileId, variant.id, found.mapValues { it.value.command.id })
    }

    /**
     * Passive listening heard traffic (D44). No read request has been sent. The user chooses:
     * continue with read requests, or stop and send the log for decoding.
     */
    data class Heard(val traffic: List<HeardTraffic>) : CheckOutcome

    /** Stopped at the first unexpected reply. */
    data class Stopped(val reason: String) : CheckOutcome

    /** No code variant answered (wrong car profile, car off, or adapter not in the car). */
    data class NothingFound(val reason: String) : CheckOutcome
}

/** The result of a passed check, saved per adapter + profile so later connections poll directly. */
data class SavedSetup(
    val profileId: String,
    val variantId: String,
    val commandIds: Map<Measurement, String>,
)

/** Why polling stopped. Every stop waits for the user to tap Connect again (design v1.5.8). */
sealed interface StopReason {
    val message: String

    data class CarQuiet(override val message: String) : StopReason
    data class Unexpected(override val message: String) : StopReason
    data class LinkLost(override val message: String = "The adapter's Bluetooth link was lost.") : StopReason
    data class Blocked(override val message: String) : StopReason
    data class SetupRejected(override val message: String) : StopReason
}

/**
 * Talks to the car through one [AdapterLink] (design §4.3): one command at a time, waits for the
 * reply or the timeout, and pauses [pauseMs] between commands so the CAN bus is never flooded.
 * It only ever sends commands from [profile]; the link's guard checks each one again (lock 1).
 *
 * - [firstCheck]: first connection (lock 3). It starts with passive listening (D44): the adapter's
 *   monitor mode for [listenMs] per network type, with no requests to the car. If anything is
 *   heard it stops there and the user decides. Otherwise: adapter setup plus one read request per
 *   code, stopping at the first unexpected reply.
 * - [poll]: normal polling with a saved setup. Any error reply stops it at once; three silent
 *   rounds in a row (car switched off) stop it too (lock 4). The caller then disconnects.
 */
class ObdSession(
    private val link: AdapterLink,
    private val profile: VehiclePidProfile,
    private val log: CommandLog,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pauseMs: Long = 150,
    private val readTimeoutMs: Long = 300,
    private val checkReadTimeoutMs: Long = 1_000,
    private val resetTimeoutMs: Long = 1_500,
    private val quietRoundsToStop: Int = 3,
    /** Passive listening per network type in the first check (D44). */
    private val listenMs: Long = 30_000,
    /** Short status lines for the Dashboard while the first check runs. */
    private val onProgress: (String) -> Unit = {},
) {
    private class Stop(val reason: StopReason) : Exception(reason.message)

    // ---------------------------------------------------------------- first connection (lock 3)

    suspend fun firstCheck(listenFirst: Boolean = true): CheckOutcome {
        log.note("First connection to ${profile.displayName}: check")
        if (listenFirst) {
            val heard = ArrayList<HeardTraffic>()
            for (variant in profile.codeVariants.filter { it.protocolCommand != null }.distinctBy { it.protocolCommand }) {
                onProgress("Listening on ${variant.label} for ${listenMs / 1000} s. Nothing is sent to the car…")
                try {
                    variant.listenSetup.forEach { setupOne(it) }
                    heard += listenOn(variant)
                } catch (s: Stop) {
                    return CheckOutcome.Stopped(s.reason.message)
                }
            }
            if (heard.any { it.heardAnything }) {
                log.note("Traffic heard while listening; no read request sent. Waiting for the user's choice")
                return CheckOutcome.Heard(heard)
            }
            log.note("Nothing heard while listening; continuing with read requests")
        }
        onProgress("Checking the codes with one read request each…")
        val tried = ArrayList<String>()
        for (variant in profile.codeVariants) {
            log.note("Trying ${variant.label}")
            try {
                setUp(variant)
            } catch (s: Stop) {
                return CheckOutcome.Stopped(s.reason.message)
            }
            val found = LinkedHashMap<Measurement, FoundCode>()
            for (m in Measurement.entries) {
                for (cmd in variant.readsFor(m)) {
                    val result = try {
                        read(cmd.command, checkReadTimeoutMs, variant)
                    } catch (s: Stop) {
                        return CheckOutcome.Stopped(s.reason.message)
                    }
                    when (result) {
                        is ReadResult.Data -> {
                            val value = MeasurementLimits.accept(m, profile.parse(cmd, result.data))
                            found[m] = FoundCode(cmd, value, ElmReply.toHex(result.data))
                            log.note("${m.label}: ${cmd.command} answered" + (value?.let { " → $it" } ?: " (value not understood)"))
                        }
                        is ReadResult.NotAvailable -> log.note("${cmd.command}: ${result.why}, trying the next code")
                        is ReadResult.Quiet -> log.note("${cmd.command}: ${result.why}, trying the next code")
                        is ReadResult.Unexpected -> {
                            log.note("Stopped: ${result.why}")
                            return CheckOutcome.Stopped("${cmd.command}: ${result.why}")
                        }
                    }
                    if (found.containsKey(m)) break
                }
            }
            if (found.isNotEmpty()) {
                val missing = Measurement.entries.filterNot { it in found }
                log.note("Check passed with ${variant.label}" + if (missing.isEmpty()) "" else "; not found: ${missing.joinToString { it.label }}")
                return CheckOutcome.Passed(variant, found, missing)
            }
            tried += variant.label
        }
        val why = "No answer to any code (${tried.joinToString()}). Is the car on, and is this the right car profile?"
        log.note(why)
        return CheckOutcome.NothingFound(why)
    }

    // ---------------------------------------------------------------- polling

    /**
     * Polls the codes in [setup] until something stops it (or the coroutine is cancelled because
     * the user disconnected). Calls [onTelemetry] after every round.
     */
    suspend fun poll(setup: SavedSetup, onTelemetry: suspend (VehicleTelemetry) -> Unit): StopReason {
        val variant = profile.codeVariants.firstOrNull { it.id == setup.variantId }
            ?: return StopReason.SetupRejected("The saved setup no longer matches the car profile. Run the first check again.")
        val commands = setup.commandIds.mapNotNull { (m, id) -> variant.reads.firstOrNull { it.id == id && it.measurement == m } }
        if (commands.isEmpty()) return StopReason.SetupRejected("No codes to read. Run the first check again.")
        return try {
            setUp(variant)
            var quietRounds = 0
            while (currentCoroutineContext().isActive) {
                var t = VehicleTelemetry(timeMs = clock())
                var anyData = false
                var lastQuiet = "no reply"
                for (cmd in commands) {
                    when (val r = read(cmd.command, readTimeoutMs, variant)) {
                        is ReadResult.Data -> {
                            anyData = true
                            val v = MeasurementLimits.accept(cmd.measurement, profile.parse(cmd, r.data))
                            t = when (cmd.measurement) {
                                Measurement.SOC -> t.copy(socPercent = v)
                                Measurement.BATTERY_TEMP -> t.copy(batteryTempC = v)
                                Measurement.HV_VOLTAGE -> t.copy(hvVoltage = v)
                                Measurement.HV_CURRENT -> t.copy(hvCurrentA = v)
                            }
                        }
                        is ReadResult.NotAvailable -> lastQuiet = r.why
                        is ReadResult.Quiet -> lastQuiet = r.why
                        is ReadResult.Unexpected -> throw Stop(StopReason.Unexpected("${cmd.command}: ${r.why}"))
                    }
                }
                if (anyData) {
                    quietRounds = 0
                    onTelemetry(t)
                } else if (++quietRounds >= quietRoundsToStop) {
                    throw Stop(StopReason.CarQuiet("The car stopped answering ($lastQuiet). Switched off?"))
                }
            }
            StopReason.LinkLost("Stopped")
        } catch (s: Stop) {
            log.note("Disconnecting: ${s.reason.message}")
            s.reason
        }
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun setUp(variant: CodeVariant) {
        for (cmd in variant.setupCommands) setupOne(cmd)
    }

    private suspend fun setupOne(cmd: String) {
        val reply = exchange(cmd, if (cmd == "ATZ") resetTimeoutMs else readTimeoutMs)
        if (!ElmReply.setupAccepted(cmd, reply)) {
            throw Stop(StopReason.SetupRejected("Adapter did not accept $cmd (\"${ElmReply.lines(reply, cmd).joinToString(" ")}\")"))
        }
    }

    /** Passive listening (D44): monitor mode only; nothing is sent to the car. */
    private suspend fun listenOn(variant: CodeVariant): HeardTraffic {
        if (!link.connected.value) throw Stop(StopReason.LinkLost())
        log.sent("${ReadOnlyObdGuard.LISTEN_COMMAND} (listening ${listenMs / 1000} s, nothing sent to the car)")
        val raw = try {
            link.listen(listenMs)
        } catch (e: BlockedCommandException) {
            log.blocked(ReadOnlyObdGuard.LISTEN_COMMAND, e.message ?: "blocked")
            throw Stop(StopReason.Blocked(e.message ?: "Blocked command"))
        }
        if (!link.connected.value) throw Stop(StopReason.LinkLost())
        val heard = MonitorSummary.summarise(variant.label, raw, variant.idHexLength)
        heard.examples.forEach { log.received(it) }
        log.note(
            "${variant.label}: heard ${heard.messages} messages from ${heard.senders} senders" +
                if (heard.overflowed) " (more than the adapter could buffer)" else "",
        )
        delay(pauseMs)
        return heard
    }

    private suspend fun read(command: String, timeoutMs: Long, variant: CodeVariant): ReadResult =
        ElmReply.parseRead(command, exchange(command, timeoutMs), variant.replyHeaderHexLength)

    private suspend fun exchange(command: String, timeoutMs: Long): String {
        if (!link.connected.value) throw Stop(StopReason.LinkLost())
        log.sent(command)
        val reply = try {
            link.send(command, timeoutMs)
        } catch (e: BlockedCommandException) {
            log.blocked(command, e.message ?: "blocked")
            throw Stop(StopReason.Blocked(e.message ?: "Blocked command"))
        }
        log.received(reply)
        if (!link.connected.value) throw Stop(StopReason.LinkLost())
        delay(pauseMs)
        return reply
    }
}
