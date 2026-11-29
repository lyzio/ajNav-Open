package io.github.lyzio.ajnav.vehicle

import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.lyzio.ajnav.core.obd.AdapterLink
import io.github.lyzio.ajnav.core.obd.CheckOutcome
import io.github.lyzio.ajnav.core.obd.CommandLog
import io.github.lyzio.ajnav.core.obd.ConsumptionMeter
import io.github.lyzio.ajnav.core.obd.ObdSession
import io.github.lyzio.ajnav.core.obd.ReadOnlyObdGuard
import io.github.lyzio.ajnav.core.obd.SimulatedAdapterLink
import io.github.lyzio.ajnav.core.obd.VehicleTelemetry
import io.github.lyzio.ajnav.core.obd.ble.AdapterScanner
import io.github.lyzio.ajnav.core.obd.ble.ObdBleManager
import io.github.lyzio.ajnav.feature.charging.data.ChargingPreferencesRepository
import io.github.lyzio.ajnav.feature.navigation.session.TripController
import io.github.lyzio.ajnav.feature.vehicles.MockCar
import io.github.lyzio.ajnav.feature.vehicles.MockVehicleProfile
import io.github.lyzio.ajnav.feature.vehicles.VehicleProfile
import io.github.lyzio.ajnav.feature.vehicles.VehicleProfiles
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the car link is (Dashboard status line). */
enum class LinkStatus { IDLE, CONNECTING, CHECKING, CHECK_HEARD, CHECK_PASSED, LIVE, STOPPED }

/** Everything the Dashboard and Settings show about the car link. */
data class CarLinkUi(
    val status: LinkStatus = LinkStatus.IDLE,
    val message: String? = null,
    val mock: Boolean = false,
    val telemetry: VehicleTelemetry? = null,
    val consumptionKwhPer100Km: Float? = null,
    /** The last first-connection check (shown until live data starts). */
    val check: CheckOutcome? = null,
) {
    val busy: Boolean get() = status == LinkStatus.CONNECTING || status == LinkStatus.CHECKING || status == LinkStatus.LIVE
}

/**
 * The one car link for the whole app (design §4.3, §4.7 A). It opens the Bluetooth adapter (or
 * the simulated car), runs the listen-only first check on a new adapter/profile (lock 3), polls
 * live data, and disconnects on any stop (lock 4). Every stop waits for the user to tap again
 * (design v1.5.8). The background service keeps the phone awake while a real link is open.
 *
 * Live values are shown on the Dashboard only; the planner keeps the typed battery % in v0.4.
 */
@Singleton
class VehicleConnection @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: ObdPreferences,
    private val charging: ChargingPreferencesRepository,
    private val trip: TripController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Every command and reply (lock 3), shown in Settings. */
    val log = CommandLog()

    private val _ui = MutableStateFlow(CarLinkUi())
    val ui: StateFlow<CarLinkUi> = _ui.asStateFlow()

    private var job: Job? = null
    private var link: AdapterLink? = null
    private var mockCar: MockCar? = null
    private val meter = ConsumptionMeter()
    /** A passed first check waiting for "Start live data". */
    private var pending: Pair<String, CheckOutcome.Passed>? = null

    /** Connect to the real car through the paired adapter. */
    fun connect() = start(mock = false, confirm = false)

    /** Mock mode: the simulated car, no adapter needed. */
    fun connectMock() = start(mock = true, confirm = false)

    /** After a passed first check: save it and start polling (one tap, design v1.5.8). */
    fun startLiveData() = start(mock = _ui.value.mock, confirm = true)

    /** D44: listening heard traffic and the user chose to go on with read requests. */
    fun continueWithReadRequests() = start(mock = _ui.value.mock, confirm = false, listen = false)

    fun disconnect() {
        job?.cancel()
        job = null
        _ui.update { it.copy(status = LinkStatus.IDLE, message = "Disconnected.") }
    }

    /** Mock mode only: the next read is answered with an error reply (tests lock 4). */
    fun simulateErrorReply() {
        mockCar?.injectErrorReply = true
    }

    /** Run the listen-only check again for the current adapter and profile. */
    suspend fun forgetCheck() {
        val profile = currentProfile(false)
        val adapter = prefs.adapter.first() ?: return
        prefs.clearSetup(setupKey(adapter.address, profile))
    }

    // ---------------------------------------------------------------- the connection

    private fun start(mock: Boolean, confirm: Boolean, listen: Boolean = true) {
        if (job?.isActive == true) return
        job = scope.launch { run(mock, confirm, listen) }
    }

    private suspend fun run(mock: Boolean, confirm: Boolean, listen: Boolean) {
        val profile = currentProfile(mock)
        val guard = ReadOnlyObdGuard.forProfile(profile)
        meter.reset()
        _ui.value = CarLinkUi(status = LinkStatus.CONNECTING, mock = mock, check = if (confirm) _ui.value.check else null)

        val adapter = if (mock) null else prefs.adapter.first()
        if (!mock && adapter == null) return stop("Choose your OBDLink adapter first (Settings → Car link).")
        val key = setupKey(adapter?.address ?: MOCK_ADDRESS, profile)

        val opened = try {
            open(mock, adapter, guard)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.note("Couldn't connect: ${e.message}")
            return stop("Couldn't connect to the adapter (${e.message ?: "unknown error"}). Is it in the car and powered? Tap Connect to try again.")
        }
        link = opened
        if (!mock) VehicleTelemetryService.start(context)
        try {
            val session = ObdSession(
                link = opened,
                profile = profile,
                log = log,
                // D44: 30 s per network type in the car; shorter for the simulated car.
                listenMs = if (mock) MOCK_LISTEN_MS else LISTEN_MS,
                onProgress = { text -> _ui.update { it.copy(message = text) } },
            )
            var setup = prefs.setup(key)
            if (setup == null) {
                val passed = pending?.takeIf { confirm && it.first == key }?.second
                if (passed == null) {
                    // Lock 3: the first connection only checks, then stops and waits for one tap.
                    _ui.update { it.copy(status = LinkStatus.CHECKING, message = "First connection: listening first, nothing is sent to the car…") }
                    when (val outcome = session.firstCheck(listenFirst = listen)) {
                        is CheckOutcome.Heard -> _ui.update {
                            it.copy(
                                status = LinkStatus.CHECK_HEARD,
                                check = outcome,
                                message = "Traffic heard while listening. No read request was sent. Choose: continue with read requests, or stop and send the command log.",
                            )
                        }
                        is CheckOutcome.Passed -> {
                            pending = key to outcome
                            _ui.update {
                                it.copy(status = LinkStatus.CHECK_PASSED, check = outcome, message = "First check passed. Look at the values, then tap Start live data.")
                            }
                        }
                        is CheckOutcome.Stopped -> _ui.update { it.copy(status = LinkStatus.STOPPED, check = outcome, message = "First check stopped: ${outcome.reason}") }
                        is CheckOutcome.NothingFound -> _ui.update { it.copy(status = LinkStatus.STOPPED, check = outcome, message = outcome.reason) }
                    }
                    return
                }
                setup = passed.toSetup(profile.profileId)
                prefs.saveSetup(key, setup)
                pending = null
                log.note("First check confirmed by the user; live data from now on")
            }

            _ui.update { it.copy(status = LinkStatus.LIVE, message = null, check = null) }
            val reason = session.poll(setup) { t ->
                val speed = if (mock) mockCar?.speedKmh?.toFloat() else trip.state.value.speedKmh?.toFloat()
                meter.add(t.timeMs, t.powerKw, speed)
                _ui.update { it.copy(telemetry = t, consumptionKwhPer100Km = meter.averageKwhPer100Km()) }
            }
            stop("${reason.message} Tap Connect to start again.")
        } finally {
            withContext(NonCancellable) {
                runCatching { opened.shutdown() }
                link = null
                mockCar = null
            }
        }
    }

    private suspend fun open(mock: Boolean, adapter: SavedAdapter?, guard: ReadOnlyObdGuard): AdapterLink {
        if (mock) {
            val car = MockCar()
            mockCar = car
            log.note("Mock mode: simulated car")
            return SimulatedAdapterLink(guard, car)
        }
        val a = adapter ?: error("no adapter")
        val device = AdapterScanner(context).device(a.address) ?: error("Bluetooth is off")
        log.note("Connecting to ${a.name} (${a.address})")
        val manager = ObdBleManager(context, guard)
        try {
            manager.open(device)
        } catch (e: Exception) {
            runCatching { manager.shutdown() }
            throw e
        }
        return manager
    }

    private fun stop(message: String) {
        Log.i(TAG, message)
        _ui.update { it.copy(status = LinkStatus.STOPPED, message = message) }
    }

    private suspend fun currentProfile(mock: Boolean): VehicleProfile =
        if (mock) MockVehicleProfile else charging.settings.first().profile.takeUnless { it.isSimulated } ?: VehicleProfiles.default

    private fun setupKey(address: String, profile: VehicleProfile) = "$address|${profile.profileId}"

    /** Opens the Dashboard from the notification. */
    fun launchIntent(): Intent? = context.packageManager.getLaunchIntentForPackage(context.packageName)

    private companion object {
        const val TAG = "ajNavCarLink"
        const val MOCK_ADDRESS = "mock"
        const val LISTEN_MS = 30_000L
        const val MOCK_LISTEN_MS = 5_000L
    }
}
