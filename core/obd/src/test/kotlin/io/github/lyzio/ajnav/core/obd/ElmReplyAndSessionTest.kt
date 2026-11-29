package io.github.lyzio.ajnav.core.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ElmReplyAndSessionTest {

    // ---------------------------------------------------------------- reply parsing

    @Test
    fun singleFrameHeadersOff() {
        val r = ElmReply.parseRead("22A010", "62A01000006C\r\r>", null) as ReadResult.Data
        assertEquals("00 00 6C", ElmReply.toHex(r.data))
    }

    @Test
    fun multiFrameHeadersOff() {
        val raw = "00D\r0:62A009010203\r1:04050607080913\r\r>"
        val r = ElmReply.parseRead("22A009", raw, null) as ReadResult.Data
        assertEquals(10, r.data.size)
        assertEquals(0x13, r.data[9].toInt())
    }

    @Test
    fun headersOnSingleAndMultiFrame() {
        val single = ElmReply.parseRead("222002", "7EC046220026C\r>", 3) as ReadResult.Data
        assertEquals("6C", ElmReply.toHex(single.data))
        val multi = ElmReply.parseRead("222003", "7EC1009622003010203\r7EC2104050600000000\r>", 3) as ReadResult.Data
        assertEquals("01 02 03 04 05 06", ElmReply.toHex(multi.data))
    }

    @Test
    fun notAvailableQuietAndUnexpected() {
        assertTrue(ElmReply.parseRead("22A010", "NO DATA\r>", null) is ReadResult.NotAvailable)
        assertTrue(ElmReply.parseRead("22A010", "7F2231\r>", null) is ReadResult.NotAvailable)
        assertTrue(ElmReply.parseRead("22A010", "", null) is ReadResult.Quiet)
        assertTrue(ElmReply.parseRead("22A010", "CAN ERROR\r>", null) is ReadResult.Quiet)
        assertTrue(ElmReply.parseRead("22A010", "7F2210\r>", null) is ReadResult.Unexpected)
        assertTrue(ElmReply.parseRead("22A010", "7F2233\r>", null) is ReadResult.Unexpected)
        assertTrue(ElmReply.parseRead("22A010", "?\r>", null) is ReadResult.Unexpected)
        assertTrue(ElmReply.parseRead("22A010", "62A0110000\r>", null) is ReadResult.Unexpected)
        assertTrue(ElmReply.parseRead("22A010", "BUFFER FULL\r>", null) is ReadResult.Unexpected)
        assertTrue(ElmReply.parseRead("22A010", "GARBAGE!!\r>", null) is ReadResult.Unexpected)
    }

    @Test
    fun setupReplies() {
        assertTrue(ElmReply.setupAccepted("ATZ", "ATZ\r\r\rELM327 v1.4b\r\r>"))
        assertTrue(ElmReply.setupAccepted("ATE0", "ATE0\rOK\r\r>"))
        assertTrue(ElmReply.setupAccepted("ATSP7", "OK\r>"))
        assertTrue(!ElmReply.setupAccepted("ATSP7", "?\r>"))
        assertTrue(!ElmReply.setupAccepted("ATSP7", ""))
    }

    // ---------------------------------------------------------------- session

    private val variantB = CodeVariant(
        id = "t2",
        label = "Test 11-bit",
        setupCommands = listOf("ATZ", "ATE0", "ATH1", "ATSP6", "ATSH7E4"),
        reads = listOf(ObdCommand("soc_b", "222002", Measurement.SOC)),
        replyHeaderHexLength = 3,
    )
    private val twoVariants = TestProfiles.profile("two", listOf(TestProfiles.simpleVariant, variantB))

    @Test
    fun firstCheckPassesAndOnlySendsDeclaredCommands() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard) { cmd ->
            when {
                cmd == "ATZ" -> "ELM327 v1.4b"
                cmd.startsWith("AT") -> "OK"
                cmd == "22A010" -> "62A01000002A"
                cmd == "22A009" -> "NO DATA"
                else -> "?"
            }
        }
        val out = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck()
        out as CheckOutcome.Passed
        assertEquals(42f, out.found[Measurement.SOC]!!.value)
        assertTrue(Measurement.BATTERY_TEMP in out.missing)
        assertTrue("every command sent must be declared", link.sent.all { it in guard.allowed || it == ReadOnlyObdGuard.LISTEN_COMMAND })
    }

    @Test
    fun firstCheckStopsAtTheFirstUnexpectedReply() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard) { cmd ->
            when {
                cmd == "ATZ" -> "ELM327 v1.4b"
                cmd.startsWith("AT") -> "OK"
                cmd == "22A010" -> "7F2222"
                else -> "62A00900000000000000000000"
            }
        }
        val out = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck()
        assertTrue(out is CheckOutcome.Stopped)
        assertEquals("nothing is sent after the unexpected reply", "22A010", link.sent.last())
    }

    @Test
    fun firstCheckStopsWhenTheAdapterRefusesSetup() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard) { cmd -> if (cmd == "ATZ") "ELM327 v1.4b" else "?" }
        val out = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck()
        assertTrue(out is CheckOutcome.Stopped)
        assertEquals(listOf("ATZ", "ATE0"), link.sent)
    }

    @Test
    fun firstCheckFallsBackToTheAltVariant() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(twoVariants)
        val link = RecordingLink(guard) { cmd ->
            when {
                cmd == "ATZ" -> "ELM327 v1.4b"
                cmd.startsWith("AT") -> "OK"
                cmd == "222002" -> "7EC04622002FF"
                else -> "NO DATA"
            }
        }
        val out = ObdSession(link, twoVariants, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck() as CheckOutcome.Passed
        assertEquals("t2", out.variant.id)
        assertEquals("soc_b", out.toSetup("two").commandIds[Measurement.SOC])
    }

    @Test
    fun pollingDisconnectsOnAnErrorReply() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        var reads = 0
        val link = RecordingLink(guard) { cmd ->
            when {
                cmd == "ATZ" -> "ELM327 v1.4b"
                cmd.startsWith("AT") -> "OK"
                ++reads < 5 -> "62A01000002A"
                else -> "7F2210"
            }
        }
        val setup = SavedSetup("test", "t1", mapOf(Measurement.SOC to "soc"))
        var rounds = 0
        val stop = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).poll(setup) { rounds++ }
        assertTrue(stop is StopReason.Unexpected)
        assertEquals(4, rounds)
    }

    @Test
    fun pollingStopsWhenTheCarGoesQuiet() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard) { cmd -> if (cmd == "ATZ") "ELM327" else if (cmd.startsWith("AT")) "OK" else "NO DATA" }
        val setup = SavedSetup("test", "t1", mapOf(Measurement.SOC to "soc"))
        val stop = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).poll(setup) { }
        assertTrue(stop is StopReason.CarQuiet)
    }

    @Test
    fun pollingStopsWhenTheLinkDrops() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        lateinit var link: RecordingLink
        var reads = 0
        link = RecordingLink(guard) { cmd ->
            when {
                cmd == "ATZ" -> "ELM327"
                cmd.startsWith("AT") -> "OK"
                else -> {
                    if (++reads == 3) link.drop()
                    "62A01000002A"
                }
            }
        }
        val setup = SavedSetup("test", "t1", mapOf(Measurement.SOC to "soc"))
        val stop = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).poll(setup) { }
        assertTrue(stop is StopReason.LinkLost)
    }

    // ---------------------------------------------------------------- passive listening (D44)

    @Test
    fun listeningComesFirstAndNothingIsAskedWhenTrafficIsHeard() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(twoVariants)
        val link = RecordingLink(guard, heard = "18FF10AA0102030405\r18FF10AA0102030406\r18FEF122AABB") { cmd ->
            if (cmd == "ATZ") "ELM327 v1.4b" else if (cmd.startsWith("AT")) "OK" else "62A01000002A"
        }
        val out = ObdSession(link, twoVariants, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck() as CheckOutcome.Heard
        assertEquals("both network types are listened to", 2, link.listens)
        val first = out.traffic.first()
        assertEquals(3, first.messages)
        assertEquals(2, first.senders)
        assertTrue("no read request may be sent", link.sent.none { it.startsWith("22") || it.startsWith("01") })
        assertTrue("listening uses headers on and each protocol", link.sent.containsAll(listOf("ATH1", "ATSP7", "ATSP6")))
    }

    @Test
    fun nothingHeardContinuesWithReadRequests() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard, heard = "") { cmd ->
            if (cmd == "ATZ") "ELM327 v1.4b" else if (cmd.startsWith("AT")) "OK" else if (cmd == "22A010") "62A01000002A" else "NO DATA"
        }
        val out = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck()
        assertTrue(out is CheckOutcome.Passed)
        val firstRead = link.sent.indexOfFirst { it.startsWith("22") }
        assertTrue("listening happens before any read request", link.sent.indexOf("ATMA") in 0 until firstRead)
    }

    @Test
    fun userCanSkipListeningAfterTrafficWasHeard() = runBlocking {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        val link = RecordingLink(guard, heard = "18FF10AA01") { cmd ->
            if (cmd == "ATZ") "ELM327 v1.4b" else if (cmd.startsWith("AT")) "OK" else if (cmd == "22A010") "62A01000002A" else "NO DATA"
        }
        val out = ObdSession(link, TestProfiles.simple, CommandLog(), pauseMs = 0, listenMs = 0).firstCheck(listenFirst = false)
        assertTrue(out is CheckOutcome.Passed)
        assertEquals(0, link.listens)
    }

    @Test
    fun monitorSummaryCountsMessagesAndSenders() {
        val h = MonitorSummary.summarise("11-bit", "ATMA\r1A0 01 02 03\r1A0 04 05 06\r2B4 00 11\rBUFFER FULL\r>", 3)
        assertEquals(3, h.messages)
        assertEquals(2, h.senders)
        assertTrue(h.overflowed)
        assertTrue(MonitorSummary.summarise("x", "\rSTOPPED\r>", 3).heardAnything.not())
    }

    @Test
    fun consumptionMeter() {
        val m = ConsumptionMeter()
        var t = 0L
        m.add(t, 16f, 100f)
        repeat(60) { // one minute at 100 km/h and 16 kW
            t += 1000
            m.add(t, 16f, 100f)
        }
        assertEquals(16f, m.averageKwhPer100Km()!!, 0.01f)
    }

    private class RecordingLink(
        guard: ReadOnlyObdGuard,
        val heard: String = "",
        val answer: (String) -> String,
    ) : GuardedAdapterLink(guard) {
        val sent = ArrayList<String>()
        var listens = 0
        override suspend fun monitor(durationMs: Long): String {
            listens++
            sent += "ATMA"
            return heard + "\rSTOPPED\r>"
        }
        private val _connected = MutableStateFlow(true)
        override val connected: StateFlow<Boolean> = _connected
        fun drop() {
            _connected.value = false
        }
        override suspend fun exchange(validatedCommand: String, timeoutMs: Long): String {
            sent += validatedCommand
            return answer(validatedCommand) + "\r\r>"
        }
        override suspend fun shutdown() = drop()
    }
}
