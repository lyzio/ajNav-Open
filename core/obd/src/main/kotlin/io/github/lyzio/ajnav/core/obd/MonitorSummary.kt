package io.github.lyzio.ajnav.core.obd

/**
 * What passive listening heard (D44): the number of CAN messages and of different senders
 * (message IDs), plus a few example lines for the command log. Nothing is decoded in v0.4.
 */
data class HeardTraffic(
    val protocolLabel: String,
    val messages: Int,
    val senders: Int,
    /** True if the adapter's buffer overflowed: there was more traffic than counted. */
    val overflowed: Boolean,
    val examples: List<String>,
) {
    val heardAnything: Boolean get() = messages > 0 || overflowed
}

object MonitorSummary {
    private val FRAME = Regex("[0-9A-F]+")

    /**
     * Reads the text of a monitor-mode session (headers on, spaces off). [idHexLength] is 3 for
     * 11-bit CAN and 8 for 29-bit CAN.
     */
    fun summarise(protocolLabel: String, raw: String, idHexLength: Int): HeardTraffic {
        val lines = raw.replace('>', '\n').split('\r', '\n').map { it.replace(" ", "").uppercase() }.filter { it.isNotEmpty() }
        val overflowed = lines.any { it.contains("BUFFERFULL") }
        val frames = lines.filter { FRAME.matches(it) && it.length > idHexLength + 1 }
        val ids = frames.map { it.take(idHexLength) }.toSet()
        return HeardTraffic(protocolLabel, frames.size, ids.size, overflowed, frames.take(MAX_EXAMPLES))
    }

    private const val MAX_EXAMPLES = 40
}
