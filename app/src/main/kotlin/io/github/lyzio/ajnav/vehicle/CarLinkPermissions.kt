package io.github.lyzio.ajnav.vehicle

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Runtime permissions for the car link (design §4.7 A). */
object CarLinkPermissions {

    /** Needed to find and talk to the adapter. */
    val bluetooth: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            // Before Android 12, Bluetooth scanning needs location permission.
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    /** Asked together with Bluetooth, for the "connected" notification; not required. */
    val all: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) bluetooth + Manifest.permission.POST_NOTIFICATIONS else bluetooth

    fun hasBluetooth(context: Context): Boolean = bluetooth.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun ignoringBatteryOptimisations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Android's own prompt: "Let ajNav always run in the background?" */
    @SuppressLint("BatteryLife") // keeping a device link alive is an accepted use
    fun batteryPrompt(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
}
