package io.github.lyzio.ajnav.feature.navigation.session

import android.util.Log
import io.github.lyzio.ajnav.feature.navigation.data.MapTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * T6 (design §4.7 C): "Auto" follows the car's day/night signal, on the car screen and also on the
 * phone while it is connected to the car; otherwise the phone's dark mode. Every signal from the
 * car is logged (and shown in Settings → Map) to find out why the map once went dark in day mode.
 */
@Singleton
class DisplayTheme @Inject constructor() {

    private val _carConnected = MutableStateFlow(false)
    val carConnected: StateFlow<Boolean> = _carConnected.asStateFlow()

    private val _carDark = MutableStateFlow<Boolean?>(null)
    /** The car's last day/night signal, null if no car has reported yet. */
    val carDark: StateFlow<Boolean?> = _carDark.asStateFlow()

    private val _lastSignal = MutableStateFlow<String?>(null)
    /** "Night at 14:02 (session start)", shown in Settings so the owner can compare with the car. */
    val lastSignal: StateFlow<String?> = _lastSignal.asStateFlow()

    fun carConnected(connected: Boolean) {
        _carConnected.value = connected
        Log.i(TAG, "Android Auto ${if (connected) "connected" else "disconnected"}")
    }

    /** Called with CarContext.isDarkMode at session start and on every car configuration change. */
    fun carSignal(dark: Boolean, source: String) {
        _carDark.value = dark
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val text = "${if (dark) "Night" else "Day"} at $time ($source)"
        _lastSignal.value = text
        Log.i(TAG, "Car day/night signal: isDarkMode=$dark from $source")
    }

    /** True = dark map. */
    fun resolve(theme: MapTheme, phoneDark: Boolean, onCarScreen: Boolean): Boolean = when (theme) {
        MapTheme.DARK -> true
        MapTheme.LIGHT -> false
        MapTheme.AUTO -> if (onCarScreen || _carConnected.value) _carDark.value ?: phoneDark else phoneDark
    }

    companion object {
        const val TAG = "ajNavTheme"
    }
}

/** Auto → Day → Night → Auto, for the quick buttons on the phone and in the car (T6). */
fun MapTheme.next(): MapTheme = when (this) {
    MapTheme.AUTO -> MapTheme.LIGHT
    MapTheme.LIGHT -> MapTheme.DARK
    MapTheme.DARK -> MapTheme.AUTO
}

val MapTheme.label: String
    get() = when (this) {
        MapTheme.AUTO -> "Auto"
        MapTheme.LIGHT -> "Day"
        MapTheme.DARK -> "Night"
    }
