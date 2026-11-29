package io.github.lyzio.ajnav.core.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Every command sent and every reply received (lock 3), shown in Settings. Kept in memory only:
 * it never leaves the phone unless the user copies it.
 */
class CommandLog(private val capacity: Int = 500, private val clock: () -> Long = System::currentTimeMillis) {

    enum class Kind { SENT, RECEIVED, BLOCKED, NOTE }

    data class Entry(val timeMs: Long, val kind: Kind, val text: String)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun sent(command: String) = add(Kind.SENT, command)
    fun received(reply: String) = add(Kind.RECEIVED, reply.ifBlank { "(no reply)" })
    fun blocked(command: String, reason: String) = add(Kind.BLOCKED, "$command – $reason")
    fun note(text: String) = add(Kind.NOTE, text)

    fun clear() {
        _entries.value = emptyList()
    }

    /** Plain text for copying into a bug report. */
    fun asText(format: (Long) -> String = { it.toString() }): String =
        _entries.value.joinToString("\n") { e ->
            val arrow = when (e.kind) {
                Kind.SENT -> ">>"
                Kind.RECEIVED -> "<<"
                Kind.BLOCKED -> "XX"
                Kind.NOTE -> "--"
            }
            "${format(e.timeMs)} $arrow ${e.text}"
        }

    private fun add(kind: Kind, text: String) {
        val entry = Entry(clock(), kind, text.replace('\r', ' ').trim())
        _entries.update { (it + entry).takeLast(capacity) }
    }
}
