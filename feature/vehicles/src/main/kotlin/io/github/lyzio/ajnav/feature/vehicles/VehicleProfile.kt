package io.github.lyzio.ajnav.feature.vehicles

import io.github.lyzio.ajnav.core.model.ChargeCurveStep
import io.github.lyzio.ajnav.core.obd.CodeVariant
import io.github.lyzio.ajnav.core.obd.Measurement
import io.github.lyzio.ajnav.core.obd.ObdCommand
import io.github.lyzio.ajnav.core.obd.VehiclePidProfile

/**
 * Everything ajNav knows about a car (design §4.3 C): what the charging planner needs, plus the
 * OBD codes ([VehiclePidProfile]). Community car profiles implement this and add themselves to
 * [VehicleProfiles.all]; the tests check every profile against the read-only guard.
 */
interface VehicleProfile : VehiclePidProfile {
    /** Car + driver, used for the hill (elevation) energy estimate. */
    val vehicleMassKg: Float
    /** Usable (net) battery capacity. */
    val defaultBatteryCapacityKwh: Float
    val grossBatteryCapacityKwh: Float
    /** Shown on the Dashboard only (decision D3). */
    val optimalBatteryTempCelsius: Float
    /** Below this battery temperature the charging speed is scaled down (decision D3). */
    val coldgateThresholdCelsius: Float
    /** Non-linear charge curve, steps in rising order, last step ends at 100 %. */
    val chargeCurve: List<ChargeCurveStep>
    /** Default energy use without the car link (decision D22). */
    val defaultConsumptionKwhPer100Km: Float
    /** True for the simulated car (Mock mode). */
    val isSimulated: Boolean get() = false
}

/**
 * Fiat 500e 2021, 42 kWh (Icon / La Prima). Planner values from design §4.3 C and D22.
 *
 * OBD codes (design v1.5.8, D4: all to be verified in the car):
 * - Variant A (tried first): 29-bit CAN as reported by Fiat 500e (2020+) owners, ECU DA44F1.
 *   Formulas from the owners' public notes; byte positions are unconfirmed.
 * - Variant B ("alt."): the design's original 11-bit codes to ECU 7E4. Formulas are best guesses.
 */
object Fiat500e2021Profile : VehicleProfile {
    override val profileId = "fiat500e_2021_42kwh"
    override val displayName = "Fiat 500e 2021 (42 kWh)"
    override val vehicleMassKg = 1465f
    override val defaultBatteryCapacityKwh = 37.3f
    override val grossBatteryCapacityKwh = 42.0f
    override val optimalBatteryTempCelsius = 20.0f
    override val coldgateThresholdCelsius = 15.0f
    override val chargeCurve = listOf(
        ChargeCurveStep(upToSocPercent = 50, maxPowerKw = 85f),
        ChargeCurveStep(upToSocPercent = 80, maxPowerKw = 55f),
        ChargeCurveStep(upToSocPercent = 100, maxPowerKw = 20f),
    )
    override val defaultConsumptionKwhPer100Km = 16f

    val VARIANT_A = CodeVariant(
        id = "fiat_29bit_da44",
        label = "29-bit CAN (ECU DA44F1)",
        setupCommands = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP7", "ATCP18", "ATSHDA44F1", "ATFCSH18DA44F1", "ATCRA18DAF144"),
        reads = listOf(
            ObdCommand("a_soc", "22A010", Measurement.SOC, "byte 3 / 255 × 100"),
            ObdCommand("a_temp", "22A009", Measurement.BATTERY_TEMP, "byte 10, signed °C"),
            ObdCommand("a_volt", "22A011", Measurement.HV_VOLTAGE, "bytes 5–6 / 10"),
            ObdCommand("a_curr", "22A00A", Measurement.HV_CURRENT, "(bytes 1–2 − 32768) / 20"),
        ),
        replyHeaderHexLength = null,
    )

    val VARIANT_B = CodeVariant(
        id = "fiat_11bit_7e4",
        label = "11-bit CAN (ECU 7E4, alt.)",
        setupCommands = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATSP6", "ATSH7E4"),
        reads = listOf(
            ObdCommand("b_soc", "222002", Measurement.SOC, "byte 1 / 2.55"),
            ObdCommand("b_soc_alt", "220101", Measurement.SOC, "alt., raw only"),
            ObdCommand("b_temp", "222005", Measurement.BATTERY_TEMP, "byte 1 − 40"),
            ObdCommand("b_volt", "222003", Measurement.HV_VOLTAGE, "bytes 1–2 / 10"),
            ObdCommand("b_curr", "222004", Measurement.HV_CURRENT, "(bytes 1–2 − 32768) / 10"),
        ),
        replyHeaderHexLength = 3,
    )

    override val codeVariants = listOf(VARIANT_A, VARIANT_B)

    override fun parse(command: ObdCommand, data: ByteArray): Float? {
        fun b(i: Int): Int? = data.getOrNull(i)?.toInt()?.and(0xFF)
        fun u16(i: Int): Int? = b(i)?.let { hi -> b(i + 1)?.let { lo -> hi * 256 + lo } }
        return when (command.id) {
            "a_soc" -> b(2)?.let { it / 255f * 100f }
            "a_temp" -> b(9)?.let { if (it >= 128) it - 256f else it.toFloat() }
            "a_volt" -> u16(4)?.let { it / 10f }
            "a_curr" -> u16(0)?.let { (it - 32768) / 20f }
            "b_soc" -> b(0)?.let { it / 2.55f }
            "b_temp" -> b(0)?.let { it - 40f }
            "b_volt" -> u16(0)?.let { it / 10f }
            "b_curr" -> u16(0)?.let { (it - 32768) / 10f }
            else -> null // "raw only": shown in the command log for checking
        }
    }
}

/**
 * Mock mode (design §4.3 C): a simulated Fiat 500e. It uses the Fiat's variant A codes and
 * formulas, answered by [MockCar], so the whole path (guard, session, parsing, Dashboard) runs
 * without the car or the adapter.
 */
object MockVehicleProfile : VehicleProfile by Fiat500e2021Profile {
    override val profileId = "mock_car"
    override val displayName = "Mock car (simulated Fiat 500e)"
    override val codeVariants = listOf(Fiat500e2021Profile.VARIANT_A)
    override val isSimulated = true
    override fun parse(command: ObdCommand, data: ByteArray): Float? = Fiat500e2021Profile.parse(command, data)
}

/** All car profiles the app knows. Add new cars here. */
object VehicleProfiles {
    val all: List<VehicleProfile> = listOf(Fiat500e2021Profile, MockVehicleProfile)
    val default: VehicleProfile = Fiat500e2021Profile
    /** Profiles a real adapter can be used with. */
    val real: List<VehicleProfile> get() = all.filterNot { it.isSimulated }
    fun byId(id: String?): VehicleProfile = all.firstOrNull { it.profileId == id } ?: default
}
