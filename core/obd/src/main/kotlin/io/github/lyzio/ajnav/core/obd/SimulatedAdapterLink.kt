package io.github.lyzio.ajnav.core.obd

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Answers adapter commands the way an OBDLink adapter plugged into a car would. */
fun interface CarResponder {
    /** The reply text (without the `>` prompt) to one validated command. */
    fun reply(command: String): String

    /** What the adapter hears in monitor mode (D44); empty = the car network is silent at the socket. */
    fun monitor(): String = ""
}

/**
 * The adapter for Mock mode (design §4.3 C, `MockVehicleProfile`): no Bluetooth, but it goes
 * through the same guard, session, log and disconnect rules as the real adapter.
 */
class SimulatedAdapterLink(
    guard: ReadOnlyObdGuard,
    private val responder: CarResponder,
    private val replyDelayMs: Long = 20,
) : GuardedAdapterLink(guard) {

    private val _connected = MutableStateFlow(true)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    override suspend fun exchange(validatedCommand: String, timeoutMs: Long): String {
        delay(replyDelayMs)
        return responder.reply(validatedCommand) + "\r\r>"
    }

    override suspend fun monitor(durationMs: Long): String {
        delay(durationMs)
        return responder.monitor() + "\rSTOPPED\r\r>"
    }

    override suspend fun shutdown() {
        _connected.value = false
    }
}
