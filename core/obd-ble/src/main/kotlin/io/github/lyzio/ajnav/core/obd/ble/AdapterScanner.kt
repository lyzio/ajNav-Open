package io.github.lyzio.ajnav.core.obd.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A Bluetooth LE device seen while looking for the adapter. */
data class FoundAdapter(val address: String, val name: String, val rssi: Int) {
    /** OBDLink adapters advertise names like "OBDLink CX". */
    val looksLikeObdLink: Boolean get() = name.contains("OBDLink", ignoreCase = true) || name.contains("OBD", ignoreCase = true)
}

/** Finds Bluetooth LE adapters nearby (read only: it only listens to advertisements). */
class AdapterScanner(context: Context) {

    private val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter

    val bluetoothOn: Boolean get() = bluetooth?.isEnabled == true

    /** Emits the list of devices seen so far; stops scanning when the collector stops. */
    @SuppressLint("MissingPermission") // the caller checks BLUETOOTH_SCAN first
    fun scan(): Flow<List<FoundAdapter>> = callbackFlow {
        val scanner = bluetooth?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val seen = LinkedHashMap<String, FoundAdapter>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: return
                seen[result.device.address] = FoundAdapter(result.device.address, name, result.rssi)
                trySend(seen.values.sortedWith(compareByDescending<FoundAdapter> { it.looksLikeObdLink }.thenByDescending { it.rssi }))
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("Bluetooth scan failed ($errorCode)"))
            }
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    /** The saved adapter as an Android device object (no connection is made). */
    @SuppressLint("MissingPermission")
    fun device(address: String) = bluetooth?.getRemoteDevice(address)
}
