package io.github.lyzio.ajnav.core.obd

import kotlinx.coroutines.flow.StateFlow

/**
 * A connection to an OBD adapter (the OBDLink CX, or the simulated car).
 *
 * Only two classes may implement this (checked by the lock-2 source scan test):
 * [GuardedAdapterLink] and the Bluetooth `ObdBleManager`. Both run [ReadOnlyObdGuard.validateOrThrow]
 * inside [send], the only way to write to the adapter (lock 1).
 */
interface AdapterLink {
    /**
     * Sends one command and returns the adapter's reply text up to its `>` prompt, or an empty
     * string when nothing arrived within [timeoutMs]. Throws [BlockedCommandException] for
     * anything the guard refuses; such a command is never written.
     */
    suspend fun send(command: String, timeoutMs: Long): String

    /**
     * Passive listening (D44): puts the adapter in monitor mode ([ReadOnlyObdGuard.LISTEN_COMMAND])
     * for [durationMs], then stops it with a lone carriage return, and returns everything heard.
     * Nothing is sent to the car. The guard's listen check runs first, inside this function.
     */
    suspend fun listen(durationMs: Long): String

    /** False once the link has dropped or [shutdown] was called. */
    val connected: StateFlow<Boolean>

    suspend fun shutdown()
}

/**
 * Base class for adapter links that are not the Bluetooth manager (the simulated car, test
 * doubles). [send] is final: the guard always runs first, and subclasses only see commands that
 * passed it, in [exchange], which nobody outside the subclass can call.
 */
abstract class GuardedAdapterLink(private val guard: ReadOnlyObdGuard) : AdapterLink {

    final override suspend fun send(command: String, timeoutMs: Long): String {
        val wire = guard.validateOrThrow(command)
        return exchange(wire, timeoutMs)
    }

    final override suspend fun listen(durationMs: Long): String {
        guard.validateListenOrThrow(ReadOnlyObdGuard.LISTEN_COMMAND)
        return monitor(durationMs)
    }

    /** Sends an already validated command to the adapter and waits for the reply. */
    protected abstract suspend fun exchange(validatedCommand: String, timeoutMs: Long): String

    /** Runs the adapter's monitor mode for [durationMs] and returns what was heard. */
    protected abstract suspend fun monitor(durationMs: Long): String
}
