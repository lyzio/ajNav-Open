package io.github.lyzio.ajnav.core.obd

/** How a read command was answered. */
sealed interface ReadResult {
    /** A positive reply; [data] are the bytes after the service byte and identifier. */
    class Data(val data: ByteArray) : ReadResult

    /** The car says it doesn't have this value (`NO DATA`, `7F 22 31/12/11`): try the next code. */
    data class NotAvailable(val why: String) : ReadResult

    /** No answer at all, or the adapter couldn't reach the car (e.g. the car is switched off). */
    data class Quiet(val why: String) : ReadResult

    /** Anything unexpected: a refusal, garbage, `?`, a reply to a different question. */
    data class Unexpected(val why: String) : ReadResult
}

/** Reads ELM327/STN reply text (design §4.3 A). */
object ElmReply {

    private val QUIET = listOf("NO DATA", "CAN ERROR", "UNABLE TO CONNECT", "SEARCHING", "STOPPED", "BUS BUSY")
    private val ERRORS = listOf("?", "BUFFER FULL", "BUS ERROR", "DATA ERROR", "FB ERROR", "LV RESET", "ACT ALERT", "ERR")

    /** "Not supported" negative reply codes for a read: request out of range, sub-function/service not supported. */
    private val NOT_SUPPORTED_NRC = setOf(0x31, 0x12, 0x11)

    /** Reply lines without the prompt, echo, blank lines and "SEARCHING...". */
    fun lines(raw: String, sentCommand: String? = null): List<String> =
        raw.replace('>', '\n').split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.startsWith("SEARCHING") }
            .filterNot { sentCommand != null && it.replace(" ", "").equals(sentCommand, ignoreCase = true) }

    /** True if an adapter setup command was accepted. */
    fun setupAccepted(command: String, raw: String): Boolean {
        val l = lines(raw, command)
        if (l.isEmpty()) return false
        if (command == "ATZ") return l.any { it.contains("ELM", ignoreCase = true) || it.contains("STN", ignoreCase = true) || it.contains("OBDLINK", ignoreCase = true) }
        return l.last().equals("OK", ignoreCase = true)
    }

    /**
     * Reads the reply to a service 22 / 01 [command]. [headerHexLength] is the CAN header length
     * per line when headers are on (ATH1), or null when they are off (ATH0).
     */
    fun parseRead(command: String, raw: String, headerHexLength: Int?): ReadResult {
        val l = lines(raw, command)
        if (l.isEmpty()) return ReadResult.Quiet("no reply")
        val joined = l.joinToString(" ").uppercase()
        QUIET.firstOrNull { joined.contains(it) }?.let { word ->
            return if (word == "NO DATA") ReadResult.NotAvailable(word) else ReadResult.Quiet(word)
        }
        ERRORS.firstOrNull { e -> l.any { it.uppercase() == e || (e.length > 2 && it.uppercase().contains(e)) } }?.let {
            return ReadResult.Unexpected("adapter said \"$it\"")
        }

        val bytes = payload(l, headerHexLength) ?: return ReadResult.Unexpected("unreadable reply \"${l.joinToString(" ")}\"")
        val service = command.substring(0, 2).toInt(16)
        val idBytes = hexToBytes(command.substring(2)) ?: return ReadResult.Unexpected("bad command")

        if (bytes.size >= 3 && bytes[0].u() == 0x7F && bytes[1].u() == service) {
            val nrc = bytes[2].u()
            return if (nrc in NOT_SUPPORTED_NRC) {
                ReadResult.NotAvailable("not supported (7F ${hex(service)} ${hex(nrc)})")
            } else {
                ReadResult.Unexpected("car refused: 7F ${hex(service)} ${hex(nrc)}")
            }
        }
        val positive = service + 0x40
        if (bytes.isEmpty() || bytes[0].u() != positive) {
            return ReadResult.Unexpected("unexpected reply \"${l.joinToString(" ")}\"")
        }
        if (bytes.size < 1 + idBytes.size) return ReadResult.Unexpected("reply too short")
        for (i in idBytes.indices) {
            if (bytes[1 + i] != idBytes[i]) return ReadResult.Unexpected("reply for a different identifier")
        }
        return ReadResult.Data(bytes.copyOfRange(1 + idBytes.size, bytes.size))
    }

    /**
     * Puts one (possibly multi-frame) reply back together.
     * Headers off: either one line of data, or "count" + "0: …", "1: …" lines.
     * Headers on: each line is header + ISO-TP frame (single, first or consecutive frame).
     */
    internal fun payload(lines: List<String>, headerHexLength: Int?): ByteArray? {
        val clean = lines.map { it.replace(" ", "").uppercase() }
        if (headerHexLength == null) {
            val framed = clean.filter { it.matches(Regex("[0-9A-F]:[0-9A-F]*")) }
            if (framed.isEmpty()) {
                if (clean.size != 1) return null
                return hexToBytes(clean[0])
            }
            val length = clean.firstOrNull { it.matches(Regex("[0-9A-F]{3}")) }?.toInt(16)
            val data = framed.sortedBy { it.substringBefore(':').toInt(16) }
                .joinToString("") { it.substringAfter(':') }
            val bytes = hexToBytes(data) ?: return null
            return if (length != null && length <= bytes.size) bytes.copyOf(length) else bytes
        }
        val frames = clean.map { line ->
            if (line.length <= headerHexLength) return null
            hexToBytes(line.substring(headerHexLength)) ?: return null
        }
        val first = frames.firstOrNull() ?: return null
        if (first.isEmpty()) return null
        return when (first[0].u() shr 4) {
            0 -> {
                val len = first[0].u() and 0x0F
                if (len == 0 || first.size < 1 + len) null else first.copyOfRange(1, 1 + len)
            }
            1 -> {
                if (first.size < 2) return null
                val len = ((first[0].u() and 0x0F) shl 8) or first[1].u()
                val out = ArrayList<Byte>()
                first.drop(2).forEach { out += it }
                frames.drop(1).forEach { f -> if (f.isNotEmpty() && f[0].u() shr 4 == 2) f.drop(1).forEach { out += it } }
                if (out.size < len) null else out.take(len).toByteArray()
            }
            else -> null
        }
    }

    fun hexToBytes(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0 || !hex.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }) return null
        return ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString(" ") { hex(it.u()) }

    private fun hex(v: Int) = v.toString(16).uppercase().padStart(2, '0')

    private fun Byte.u(): Int = toInt() and 0xFF
}
