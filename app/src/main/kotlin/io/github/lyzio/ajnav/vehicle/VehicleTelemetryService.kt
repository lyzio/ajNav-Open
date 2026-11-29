package io.github.lyzio.ajnav.vehicle

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import io.github.lyzio.ajnav.R
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the car link running with the screen off (design §4.7 A, `VehicleTelemetryService`):
 * a foreground service of type "connected device" with a partial wake lock, so Doze on
 * GrapheneOS/LineageOS doesn't stop the polling. It stops itself as soon as the link stops.
 */
@AndroidEntryPoint
class VehicleTelemetryService : Service() {

    @Inject lateinit var connection: VehicleConnection

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            connection.disconnect()
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Connecting to the car…"), type)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ajNav:carLink")
                .apply { acquire(MAX_WAKE_MS) }
        }
        if (watching) return START_NOT_STICKY
        watching = true
        scope.launch {
            connection.ui.collect { ui ->
                if (!ui.busy) {
                    stopSelf()
                    return@collect
                }
                val t = ui.telemetry
                val soc = t?.socPercent
                val text = when {
                    ui.status == LinkStatus.CHECKING -> "First connection check…"
                    soc != null -> buildString {
                        append("${soc.roundToInt()} %")
                        t?.batteryTempC?.let { append(" · battery ${it.roundToInt()} °C") }
                        t?.powerKw?.let { append(" · ${String.format(java.util.Locale.getDefault(), "%.1f", it)} kW") }
                    }
                    else -> "Connected to the car"
                }
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_car_logo)
        .setContentTitle("ajNav car link")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(
            connection.launchIntent()?.let {
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            },
        )
        .addAction(
            0,
            "Disconnect",
            PendingIntent.getService(
                this,
                1,
                Intent(this, VehicleTelemetryService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Car link", NotificationManager.IMPORTANCE_LOW))
        }
    }

    companion object {
        private const val CHANNEL = "car_link"
        private const val NOTIFICATION_ID = 40
        private const val ACTION_STOP = "io.github.lyzio.ajnav.STOP_CAR_LINK"
        /** Safety net: the wake lock is never held longer than this. */
        private const val MAX_WAKE_MS = 6L * 3600 * 1000

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, VehicleTelemetryService::class.java))
        }
    }
}
