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
 * Lock 1 (design §4.3 B): [send] is the ONLY function in the app that writes to the adapter and
 * it runs [ReadOnlyObdGuard.validateOrThrow] first. One command at a time: the next is never sent
 * before the `>` prompt or the timeout. The lock-2 source scan test fails the build if another
 * write appears anywhere.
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
            val target = commandChar ?: return@withLock ""
            val reply = CompletableDeferred<String>()
            synchronized(buffer) {
                buffer.setLength(0)
                waiter = reply
            }
            val type = if (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }
            writeCharacteristic(target, (wire + "\r").toByteArray(Charsets.US_ASCII), type).suspend()
            val text = withTimeoutOrNull(timeoutMs) { reply.await() }
            synchronized(buffer) {
                waiter = null
                text ?: ""
            }
        }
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
            buffer.append(String(bytes, Charsets.US_ASCII))
            if (buffer.contains('>')) waiter?.complete(buffer.toString())
        }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val REPLY: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val COMMAND: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        private const val CONNECT_TIMEOUT_MS = 15_000L
    }
}
