package io.github.lyzio.ajnav.core.obd

/** What a read command measures (design §3 scope: charging, consumption and navigation only). */
enum class Measurement(val label: String) {
    SOC("State of charge"),
    BATTERY_TEMP("Battery temperature"),
    HV_VOLTAGE("High-voltage battery voltage"),
    HV_CURRENT("High-voltage battery current"),
}

/**
 * One read command of a car profile, e.g. `22A010`.
 * [command] is written without spaces; [id] is stable and is what the app stores.
 */
data class ObdCommand(
    val id: String,
    val command: String,
    val measurement: Measurement,
    /** Shown in the command log and the first-connection check. */
    val note: String = "",
)

/**
 * One way of talking to a car: the adapter setup and the reads, tried in order (design §4.3 C,
 * v1.5.8). For each [Measurement] the first command is the main one, later ones are "alt.".
 */
data class CodeVariant(
    val id: String,
    val label: String,
    /** Adapter setup only (AT commands); never sent to the car itself. */
    val setupCommands: List<String>,
    val reads: List<ObdCommand>,
    /** Length of the CAN header in each reply line when headers are on (ATH1), else null. */
    val replyHeaderHexLength: Int?,
) {
    fun readsFor(m: Measurement): List<ObdCommand> = reads.filter { it.measurement == m }

    /** The adapter's protocol command in [setupCommands] (e.g. ATSP7). */
    val protocolCommand: String? get() = setupCommands.firstOrNull { it.startsWith("ATSP") }

    /**
     * Adapter setup for passive listening on this variant's network (D44): reset, no echo, no
     * spaces, headers on (to tell senders apart) and the protocol. Adapter settings only.
     */
    val listenSetup: List<String> get() = listOfNotNull("ATZ", "ATE0", "ATL0", "ATS0", "ATH1", protocolCommand)

    /** CAN ID length in reply lines with headers on: 8 hex digits for 29-bit (ATSP7/9), else 3. */
    val idHexLength: Int get() = if (protocolCommand == "ATSP7" || protocolCommand == "ATSP9") 8 else 3
}

/**
 * The OBD part of a car profile (design §4.3 C). Community car profiles implement this;
 * [ReadOnlyObdGuard.forProfile] refuses any profile that declares a command outside the rules.
 */
interface VehiclePidProfile {
    val profileId: String
    val displayName: String
    /** Tried in order on the first connection; the first one that answers is kept. */
    val codeVariants: List<CodeVariant>

    /**
     * Turns the data bytes of a positive reply (after the service byte and the identifier)
     * into a value for [command]'s measurement, or null if it can't be read.
     * Units: % for SOC, °C for BATTERY_TEMP, V for HV_VOLTAGE, A for HV_CURRENT
     * (positive = energy taken from the battery).
     */
    fun parse(command: ObdCommand, data: ByteArray): Float?
}

/** Sanity limits: values outside them are treated as "not read" rather than shown. */
object MeasurementLimits {
    fun accept(m: Measurement, value: Float?): Float? {
        if (value == null || value.isNaN() || value.isInfinite()) return null
        val ok = when (m) {
            Measurement.SOC -> value in 0f..100f
            Measurement.BATTERY_TEMP -> value in -40f..80f
            Measurement.HV_VOLTAGE -> value in 50f..1000f
            Measurement.HV_CURRENT -> value in -1000f..1000f
        }
        return if (ok) value else null
    }
}
