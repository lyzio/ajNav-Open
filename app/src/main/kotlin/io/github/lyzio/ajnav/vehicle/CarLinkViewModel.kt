package io.github.lyzio.ajnav.vehicle

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.lyzio.ajnav.core.obd.CommandLog
import io.github.lyzio.ajnav.core.obd.ble.AdapterScanner
import io.github.lyzio.ajnav.core.obd.ble.FoundAdapter
import io.github.lyzio.ajnav.feature.charging.data.ChargingPreferencesRepository
import io.github.lyzio.ajnav.feature.vehicles.VehicleProfile
import io.github.lyzio.ajnav.feature.vehicles.VehicleProfiles
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Adapter search state for the picker dialog. */
sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val found: List<FoundAdapter>) : ScanState
    data class Failed(val message: String) : ScanState
}

/** Shared by the Dashboard tab and the Car link section in Settings. */
@HiltViewModel
class CarLinkViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: VehicleConnection,
    private val prefs: ObdPreferences,
    private val charging: ChargingPreferencesRepository,
) : ViewModel() {

    val ui: StateFlow<CarLinkUi> = connection.ui
    val log: CommandLog get() = connection.log

    val adapter: StateFlow<SavedAdapter?> = prefs.adapter.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val profile: StateFlow<VehicleProfile> = charging.settings.map { it.profile }
        .stateIn(viewModelScope, SharingStarted.Eagerly, VehicleProfiles.default)
    val batteryPromptDone: StateFlow<Boolean> = prefs.batteryPromptDone.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _scan = MutableStateFlow<ScanState>(ScanState.Idle)
    val scan: StateFlow<ScanState> = _scan.asStateFlow()
    private var scanJob: Job? = null

    fun connect() = connection.connect()
    fun connectMock() = connection.connectMock()
    fun startLiveData() = connection.startLiveData()
    fun continueWithReadRequests() = connection.continueWithReadRequests()
    fun disconnect() = connection.disconnect()
    fun simulateErrorReply() = connection.simulateErrorReply()

    fun setProfile(p: VehicleProfile) = viewModelScope.launch { charging.setProfile(p.profileId) }

    fun forgetAdapter() = viewModelScope.launch {
        connection.disconnect()
        prefs.forgetAdapter()
    }

    fun redoCheck() = viewModelScope.launch { connection.forgetCheck() }

    fun batteryPromptShown() = viewModelScope.launch { prefs.setBatteryPromptDone() }

    fun startScan() {
        scanJob?.cancel()
        val scanner = AdapterScanner(context)
        if (!scanner.bluetoothOn) {
            _scan.value = ScanState.Failed("Bluetooth is off. Turn it on and try again.")
            return
        }
        _scan.value = ScanState.Scanning(emptyList())
        scanJob = viewModelScope.launch {
            try {
                withTimeoutOrNull(SCAN_MS) {
                    scanner.scan().collect { _scan.value = ScanState.Scanning(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _scan.value = ScanState.Failed(e.message ?: "Bluetooth search failed")
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _scan.value = ScanState.Idle
    }

    fun choose(found: FoundAdapter) = viewModelScope.launch {
        stopScan()
        connection.disconnect()
        prefs.setAdapter(SavedAdapter(found.address, found.name))
    }

    override fun onCleared() {
        scanJob?.cancel()
    }

    private companion object {
        const val SCAN_MS = 20_000L
    }
}
