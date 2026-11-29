package io.github.lyzio.ajnav.feature.vehicles

import io.github.lyzio.ajnav.core.obd.CheckOutcome
import io.github.lyzio.ajnav.core.obd.CommandLog
import io.github.lyzio.ajnav.core.obd.Measurement
import io.github.lyzio.ajnav.core.obd.ObdSession
import io.github.lyzio.ajnav.core.obd.ReadOnlyObdGuard
import io.github.lyzio.ajnav.core.obd.SimulatedAdapterLink
import io.github.lyzio.ajnav.core.obd.StopReason
import io.github.lyzio.ajnav.core.obd.VehicleTelemetry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleProfileTest {
    @Test
    fun everyProfileHasAValidChargeCurve() {
        VehicleProfiles.all.forEach { p ->
            val ups = p.chargeCurve.map { it.upToSocPercent }
            assertEquals("${p.profileId}: curve must end at 100 %", 100, ups.last())
            assertTrue("${p.profileId}: curve must rise", ups.zipWithNext().all { (a, b) -> b > a })
            assertTrue(p.chargeCurve.all { it.maxPowerKw > 0f })
            assertTrue(p.defaultBatteryCapacityKwh <= p.grossBatteryCapacityKwh)
        }
    }

    @Test
    fun unknownIdFallsBackToDefault() {
        assertEquals(Fiat500e2021Profile, VehicleProfiles.byId("nope"))
    }

    /** Lock 2: every car profile's commands must pass the read-only guard (else the build breaks). */
    @Test
    fun everyProfilePassesTheReadOnlyGuard() {
        VehicleProfiles.all.forEach { p ->
            val guard = ReadOnlyObdGuard.forProfile(p) // throws for a forbidden command
            assertTrue("${p.profileId}: needs at least one code variant", p.codeVariants.isNotEmpty())
            p.codeVariants.forEach { v ->
                (v.setupCommands + v.reads.map { it.command }).forEach { cmd ->
                    assertTrue("${p.profileId}/${v.id}: $cmd", guard.isAllowed(cmd))
                    val service = cmd.take(2)
                    assertTrue("$cmd uses a blocked service", service !in ReadOnlyObdGuard.BLOCKED_SERVICES)
                }
                assertTrue("${v.id} must read the state of charge", v.readsFor(Measurement.SOC).isNotEmpty())
                assertEquals("${v.id}: ids must be unique", v.reads.size, v.reads.map { it.id }.toSet().size)
            }
        }
    }

    @Test
    fun fiatFormulas() {
        val a = Fiat500e2021Profile.VARIANT_A
        fun parse(id: String, vararg bytes: Int) =
            Fiat500e2021Profile.parse(a.reads.first { it.id == id }, ByteArray(bytes.size) { bytes[it].toByte() })
        assertEquals(42.35f, parse("a_soc", 0, 0, 0x6C)!!, 0.01f)
        assertEquals(-5f, parse("a_temp", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFB)!!, 0.01f)
        assertEquals(349.6f, parse("a_volt", 0, 0, 0, 0, 0x0D, 0xA8)!!, 0.01f)
        assertEquals(0.8f, parse("a_curr", 0x80, 0x10)!!, 0.01f)
    }

    @Test
    fun mockCarPassesTheFirstCheckAndPolls() = runBlocking {
        val car = MockCar()
        val link = SimulatedAdapterLink(ReadOnlyObdGuard.forProfile(MockVehicleProfile), car, replyDelayMs = 0)
        val log = CommandLog()
        val session = ObdSession(link, MockVehicleProfile, log, pauseMs = 0, listenMs = 0)
        val check = session.firstCheck() as CheckOutcome.Passed
        assertEquals(emptyList<Measurement>(), check.missing)
        val soc = check.found[Measurement.SOC]!!.value!!
        assertEquals(80f, soc, 0.5f)
        assertNotNull(check.found[Measurement.BATTERY_TEMP]!!.value)
        assertNotNull(check.found[Measurement.HV_VOLTAGE]!!.value)

        val seen = ArrayList<VehicleTelemetry>()
        var injected = false
        val stop = session.poll(check.toSetup(MockVehicleProfile.profileId)) { t ->
            seen += t
            if (seen.size == 5 && !injected) {
                car.injectErrorReply = true // lock 4: the next read is refused
                injected = true
            }
        }
        assertTrue("an error reply must disconnect", stop is StopReason.Unexpected)
        assertEquals(5, seen.size)
        assertTrue(seen.all { it.socPercent != null && it.hvVoltage != null && it.powerKw != null })
    }

    @Test
    fun mockCarThatBroadcastsStopsTheCheckBeforeAnyReadRequest() = runBlocking {
        val car = MockCar().apply { broadcasts = true }
        val link = SimulatedAdapterLink(ReadOnlyObdGuard.forProfile(MockVehicleProfile), car, replyDelayMs = 0)
        val out = ObdSession(link, MockVehicleProfile, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck()
        assertTrue(out is io.github.lyzio.ajnav.core.obd.CheckOutcome.Heard)
    }
}
