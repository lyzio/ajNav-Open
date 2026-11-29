package io.github.lyzio.ajnav.core.obd

import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Lock 2 (design §4.3 B): these tests break the build if the whitelist can be bypassed. */
class ReadOnlyObdGuardTest {

    private val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)

    @Test
    fun profileCommandsPass() {
        TestProfiles.simple.codeVariants.flatMap { it.setupCommands + it.reads.map { r -> r.command } }.forEach {
            assertTrue("$it should pass", guard.isAllowed(it))
        }
        // Spaces and lower case are normalised.
        assertEquals("22A010", guard.validateOrThrow("22 a0 10"))
    }

    @Test
    fun blockedServiceListMatchesTheDesign() {
        val design = setOf("04", "10", "11", "14", "27", "2E", "3D", "2F", "31", "34", "36", "37", "03", "07", "19", "09")
        assertEquals(design, ReadOnlyObdGuard.BLOCKED_SERVICES)
        assertTrue("ATRV" in ReadOnlyObdGuard.BLOCKED_AT)
    }

    @Test
    fun everyBlockedServiceIsRefusedEvenIfAProfileDeclaresIt() {
        for (service in ReadOnlyObdGuard.BLOCKED_SERVICES) {
            for (cmd in listOf(service, service + "00", service + "01", service + "0100", service + "FF00")) {
                assertFalse("$cmd must be blocked", guard.isAllowed(cmd))
                assertProfileRejected(cmd)
            }
        }
    }

    @Test
    fun outOfScopeCommandsAreRefused() {
        val outOfScope = listOf(
            "03", "07", "1902FF", "190A", // fault codes
            "0902", "0904", "22F190", "22F18C", "22F197", // VIN and ECU identity
            "ATRV", // 12 V battery
            "1003", "1002", "1101", "2701", "2E2002AA", "3101FF00", "3400", "3601", "37",
            "ATMA", "ATBD", "ATWS", "ATD", "ATPP0CSV01", "ATSPA", "ATSP0", "ATCAF0", "ATST10", "ATZZ",
            "STI", "STDI", "STPX", "STFAC", "STSBR115200",
            "", " ", "2", "22", "22A0", "22A01", "22A01000", "010C00", "01",
        )
        outOfScope.forEach { cmd ->
            assertFalse("\"$cmd\" must be blocked", guard.isAllowed(cmd))
            assertProfileRejected(cmd)
        }
    }

    @Test
    fun readsNotDeclaredByTheProfileAreRefused() {
        listOf("2220FF", "22A011", "010C", "0105", "ATSH7E0", "ATSH7E5", "ATCRA7EC", "ATCP19").forEach {
            assertFalse("$it isn't in the test profile", guard.isAllowed(it))
        }
    }

    @Test
    fun injectionAttemptsAreRefused() {
        listOf(
            "22A010\rATRV", "22A010\r04", "22A010\n", "22A010;04", "22A010\u0000", "ATZ\r0902",
            "22A010 \t", "22A010>", "22A010\r", "ÄTZ", "22A010" + " ".repeat(40),
        ).forEach { assertFalse("injection \"${it.replace("\r", "\\r")}\" must be blocked", guard.isAllowed(it)) }
    }

    @Test
    fun randomStringsNeverSlipThrough() {
        val alphabet = "0123456789ABCDEFATSHRVZXPLC \r\n;:".toCharArray()
        val r = Random(42)
        repeat(200_000) {
            val s = String(CharArray(r.nextInt(1, 14)) { alphabet[r.nextInt(alphabet.size)] })
            if (guard.isAllowed(s)) {
                val n = ReadOnlyObdGuard.normalise(s)
                assertTrue("\"$s\" passed but isn't exactly declared", n in guard.allowed)
            }
        }
    }

    @Test
    fun guardedLinkNeverWritesABlockedCommand() = runBlocking {
        val link = CountingLink(guard)
        for (cmd in listOf("04", "ATRV", "0902", "2E2002AA", "1101", "22F190")) {
            try {
                link.send(cmd, 300)
                fail("$cmd should have been blocked")
            } catch (e: BlockedCommandException) {
                // expected
            }
        }
        assertEquals("nothing may reach the adapter", 0, link.writes)
        link.send("22A010", 300)
        assertEquals(1, link.writes)
    }

    private fun assertProfileRejected(cmd: String) {
        val bad = TestProfiles.withExtraRead(cmd)
        try {
            ReadOnlyObdGuard.forProfile(bad)
            fail("A profile declaring \"$cmd\" must be refused")
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    private class CountingLink(guard: ReadOnlyObdGuard) : GuardedAdapterLink(guard) {
        var writes = 0
        override val connected: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun exchange(validatedCommand: String, timeoutMs: Long): String {
            writes++
            return "62A01000002A\r>"
        }
        override suspend fun monitor(durationMs: Long): String = ""

        override suspend fun shutdown() = Unit
    }
}

internal object TestProfiles {
    val simpleVariant = CodeVariant(
        id = "t1",
        label = "Test 29-bit",
        setupCommands = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP7", "ATCP18", "ATSHDA44F1", "ATFCSH18DA44F1", "ATCRA18DAF144"),
        reads = listOf(
            ObdCommand("soc", "22A010", Measurement.SOC),
            ObdCommand("temp", "22A009", Measurement.BATTERY_TEMP),
        ),
        replyHeaderHexLength = null,
    )

    val simple: VehiclePidProfile = profile("test", listOf(simpleVariant))

    fun withExtraRead(cmd: String): VehiclePidProfile =
        profile("bad", listOf(simpleVariant.copy(reads = simpleVariant.reads + ObdCommand("x", cmd, Measurement.SOC))))

    fun profile(id: String, variants: List<CodeVariant>) = object : VehiclePidProfile {
        override val profileId = id
        override val displayName = id
        override val codeVariants = variants
        override fun parse(command: ObdCommand, data: ByteArray): Float? = data.getOrNull(2)?.toInt()?.and(0xFF)?.toFloat()
    }
}
