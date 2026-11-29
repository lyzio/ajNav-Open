package io.github.lyzio.ajnav.core.obd.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import io.github.lyzio.ajnav.core.obd.AdapterLink
import io.github.lyzio.ajnav.core.obd.ReadOnlyObdGuard
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.ktx.suspend
import no.nordicsemi.android.ble.observer.ConnectionObserver

/**
 * Bluetooth LE link to the OBDLink CX (design §4.3 A), built on Nordic's BLE library.
 * GATT service FFF0: FFF1 notifies replies, FFF2 takes commands. MTU 512 is requested.
 *
 * Lock 1 (design §4.3 B): [send] (read requests and adapter setup) and [listen] (passive
 * monitor mode, D44) are the ONLY functions in the app that send anything to the adapter. Each
 * runs the guard first; both go through the single private [transmit]. Nothing is ever written
 * to the car. One command at a time: the next is never sent before the `>` prompt or the timeout.
 * The lock-2 source scan test fails the build if another path to the adapter appears anywhere.
 */
@SuppressLint("MissingPermission") // the caller checks BLUETOOTH_CONNECT before connecting
class ObdBleManager(
    context: Context,
    private val guard: ReadOnlyObdGuard,
) : BleManager(context), AdapterLink {

    private var commandChar: BluetoothGattCharacteristic? = null
    private var replyChar: BluetoothGattCharacteristic? = null

    private val buffer = StringBuilder()
    private var waiter: CompletableDeferred<String>? = null
    private val oneAtATime = Mutex()

    private val _connected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    init {
        setConnectionObserver(object : ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) = Unit
            override fun onDeviceConnected(device: BluetoothDevice) = Unit
            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) {
                _connected.value = false
            }
            override fun onDeviceReady(device: BluetoothDevice) {
                _connected.value = true
            }
            override fun onDeviceDisconnecting(device: BluetoothDevice) {
                _connected.value = false
            }
            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) {
                _connected.value = false
                synchronized(buffer) { waiter?.complete("") }
            }
        })
    }

    /** Connects to [device] and waits until notifications are on. Throws if it fails. */
    suspend fun open(device: BluetoothDevice) {
        connect(device)
            .useAutoConnect(false)
            .retry(2, 300)
            .timeout(CONNECT_TIMEOUT_MS)
            .suspend()
    }

    override suspend fun send(command: String, timeoutMs: Long): String {
        // Lock 1: nothing reaches the adapter without passing the whitelist.
        val wire = guard.validateOrThrow(command)
        return oneAtATime.withLock {
            val reply = expectReply()
            if (!transmit(wire + "\r")) return@withLock ""
            val text = withTimeoutOrNull(timeoutMs) { reply.await() }
            takeReply(text)
        }
    }

    override suspend fun listen(durationMs: Long): String {
        // Lock 1 for listening (D44): only the adapter's monitor mode; nothing goes to the car.
        val wire = guard.validateListenOrThrow(ReadOnlyObdGuard.LISTEN_COMMAND)
        return oneAtATime.withLock {
            val reply = expectReply()
            if (!transmit(wire + "\r")) return@withLock ""
            delay(durationMs)
            // Any character stops monitor mode; a lone carriage return is the smallest.
            transmit(STOP_MONITOR)
            val text = withTimeoutOrNull(STOP_TIMEOUT_MS) { reply.await() }
            takeReply(text ?: synchronized(buffer) { buffer.toString() })
        }
    }

    private fun expectReply(): CompletableDeferred<String> {
        val reply = CompletableDeferred<String>()
        synchronized(buffer) {
            buffer.setLength(0)
            waiter = reply
        }
        return reply
    }

    private fun takeReply(text: String?): String = synchronized(buffer) {
        waiter = null
        text ?: ""
    }

    /** The single point where bytes go to the adapter. Called only from [send] and [listen], after the guard. */
    private suspend fun transmit(text: String): Boolean {
        val target = commandChar ?: return false
        val type = if (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        writeCharacteristic(target, text.toByteArray(Charsets.US_ASCII), type).suspend()
        return true
    }

    override suspend fun shutdown() {
        runCatching { disconnect().suspend() }
        close()
        _connected.value = false
    }

    // ---------------------------------------------------------------- Nordic BleManager

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        val service = gatt.getService(SERVICE) ?: return false
        commandChar = service.getCharacteristic(COMMAND)
        replyChar = service.getCharacteristic(REPLY)
        return commandChar != null && replyChar != null
    }

    override fun initialize() {
        requestMtu(512).enqueue()
        setNotificationCallback(replyChar).with { _, data -> onReply(data.value) }
        enableNotifications(replyChar).enqueue()
    }

    override fun onServicesInvalidated() {
        commandChar = null
        replyChar = null
        _connected.value = false
    }

    private fun onReply(bytes: ByteArray?) {
        if (bytes == null) return
        synchronized(buffer) {
            if (buffer.length < MAX_BUFFER) buffer.append(String(bytes, Charsets.US_ASCII))
            if (buffer.contains('>')) waiter?.complete(buffer.toString())
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val REPLY: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val COMMAND: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val STOP_MONITOR = "\r"
        private const val STOP_TIMEOUT_MS = 2_000L
        /** Busy CAN networks can send a lot while listening; keep at most this much text. */
        private const val MAX_BUFFER = 256_000
    }
}
