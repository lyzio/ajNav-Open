package io.github.lyzio.ajnav.dashboard

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lyzio.ajnav.core.obd.CheckOutcome
import io.github.lyzio.ajnav.core.obd.Measurement
import io.github.lyzio.ajnav.feature.navigation.ui.theme.AjColors
import io.github.lyzio.ajnav.vehicle.AdapterPickerDialog
import io.github.lyzio.ajnav.vehicle.CarLinkPermissions
import io.github.lyzio.ajnav.vehicle.CarLinkUi
import io.github.lyzio.ajnav.vehicle.CarLinkViewModel
import io.github.lyzio.ajnav.vehicle.LinkStatus
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dashboard tab (design §4.7 B.1): live charge %, battery temperature (with a marker once it
 * reaches the best fast-charging temperature), power, energy use, link status and Mock mode.
 * In v0.4 these values are shown only; the planner still uses the typed battery %.
 */
@Composable
fun DashboardScreen(viewModel: CarLinkViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val adapter by viewModel.adapter.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val promptDone by viewModel.batteryPromptDone.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var permissionNote by remember { mutableStateOf<String?>(null) }

    val batteryPrompt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (CarLinkPermissions.hasBluetooth(context)) {
            permissionNote = null
            if (adapter == null) picking = true else viewModel.connect()
        } else {
            permissionNote = "Bluetooth permission is needed to talk to the adapter. Allow \"Nearby devices\" for ajNav in Android settings."
        }
    }
    fun connectReal() {
        when {
            !CarLinkPermissions.hasBluetooth(context) -> permissions.launch(CarLinkPermissions.all)
            adapter == null -> picking = true
            else -> viewModel.connect()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(AjColors.Bg)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dashboard", color = AjColors.Ice, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (ui.mock) "Mock mode · simulated Fiat 500e" else "${profile.displayName} · ${adapter?.name ?: "no adapter chosen"}",
                    color = AjColors.Muted,
                    fontSize = 13.sp,
                )
            }
        }

        StatusCard(
            ui = ui,
            onConnect = ::connectReal,
            onMock = viewModel::connectMock,
            onStartLive = viewModel::startLiveData,
            onContinueReads = viewModel::continueWithReadRequests,
            onDisconnect = viewModel::disconnect,
            onSimulateError = viewModel::simulateErrorReply,
        )
        permissionNote?.let { Text(it, color = AjColors.Coral, fontSize = 13.sp) }

        if (ui.status == LinkStatus.CHECK_PASSED || ui.status == LinkStatus.CHECK_HEARD || ui.status == LinkStatus.STOPPED) {
            ui.check?.let { CheckCard(it) }
        }

        val t = ui.telemetry
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile(
                label = "CHARGE",
                value = t?.socPercent?.let { "${it.roundToInt()} %" } ?: "–",
                modifier = Modifier.weight(1f),
                big = true,
            )
            val temp = t?.batteryTempC
            Tile(
                label = "BATTERY",
                value = temp?.let { "${it.roundToInt()} °C" } ?: "–",
                note = when {
                    temp == null -> null
                    temp >= profile.optimalBatteryTempCelsius -> "Best fast-charging temperature"
                    temp < profile.coldgateThresholdCelsius -> "Cold: slower fast charging"
                    else -> "Warming up"
                },
                noteColor = if (temp != null && temp >= profile.optimalBatteryTempCelsius) AjColors.Teal else AjColors.Muted,
                modifier = Modifier.weight(1f),
                big = true,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val p = t?.powerKw
            Tile(
                label = "POWER",
                value = p?.let { String.format(Locale.getDefault(), "%.1f kW", abs(it)) } ?: "–",
                note = p?.let { if (it < -0.2f) "Charging / regenerating" else if (it > 0.2f) "Using energy" else "Idle" },
                modifier = Modifier.weight(1f),
            )
            Tile(
                label = "ENERGY USE",
                value = ui.consumptionKwhPer100Km?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "–",
                note = "kWh/100 km, last 15 min",
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile(
                label = "HV VOLTAGE",
                value = t?.hvVoltage?.let { "${it.roundToInt()} V" } ?: "–",
                modifier = Modifier.weight(1f),
            )
            Tile(
                label = "HV CURRENT",
                value = t?.hvCurrentA?.let { String.format(Locale.getDefault(), "%.1f A", it) } ?: "–",
                modifier = Modifier.weight(1f),
            )
        }

        if (!ui.mock && adapter != null && !promptDone && !CarLinkPermissions.ignoringBatteryOptimisations(context)) {
            InfoCard(
                text = "To keep reading the car with the screen off, let ajNav run without battery restrictions.",
                button = "Allow",
                onClick = {
                    viewModel.batteryPromptShown()
                    runCatching { batteryPrompt.launch(CarLinkPermissions.batteryPrompt(context)) }
                },
            )
        }

        Text(
            "Live values are shown here only. The route planner still uses the battery % you type in the route preview (live planning comes in v0.5). " +
                "Every command sent to the car is listed in Settings → Car link → Command log.",
            color = AjColors.Muted,
            fontSize = 12.sp,
        )
    }

    if (picking) AdapterPickerDialog(viewModel, onDismiss = { picking = false })
}

@Composable
private fun StatusCard(
    ui: CarLinkUi,
    onConnect: () -> Unit,
    onMock: () -> Unit,
    onStartLive: () -> Unit,
    onContinueReads: () -> Unit,
    onDisconnect: () -> Unit,
    onSimulateError: () -> Unit,
) {
    val (label, color) = when (ui.status) {
        LinkStatus.IDLE -> "Not connected" to AjColors.Muted
        LinkStatus.CONNECTING -> "Connecting…" to AjColors.Teal
        LinkStatus.CHECKING -> "First connection check…" to AjColors.Teal
        LinkStatus.CHECK_HEARD -> "Traffic heard (nothing sent to the car)" to AjColors.Teal
        LinkStatus.CHECK_PASSED -> "First check passed" to AjColors.Teal
        LinkStatus.LIVE -> (if (ui.mock) "Live (simulated)" else "Live") to Color(0xFF6FD08C)
        LinkStatus.STOPPED -> "Disconnected" to AjColors.Coral
    }
    Surface(color = AjColors.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AjColors.Border)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(10.dp))
                Text(label, color = AjColors.Ice, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (ui.status == LinkStatus.CONNECTING || ui.status == LinkStatus.CHECKING) {
                    CircularProgressIndicator(color = AjColors.Teal, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                }
            }
            ui.message?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = AjColors.Body, fontSize = 13.sp)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (ui.status) {
                    LinkStatus.IDLE, LinkStatus.STOPPED -> {
                        PrimaryButton("Connect", onConnect, Modifier.weight(1f))
                        SecondaryButton("Mock mode", onMock, Modifier.weight(1f))
                    }
                    LinkStatus.CONNECTING, LinkStatus.CHECKING -> SecondaryButton("Cancel", onDisconnect, Modifier.weight(1f))
                    LinkStatus.CHECK_HEARD -> {
                        PrimaryButton("Continue with read requests", onContinueReads, Modifier.weight(1f))
                        SecondaryButton("Stop", onDisconnect, Modifier.weight(1f))
                    }
                    LinkStatus.CHECK_PASSED -> {
                        PrimaryButton("Start live data", onStartLive, Modifier.weight(1f))
                        SecondaryButton("Not now", onDisconnect, Modifier.weight(1f))
                    }
                    LinkStatus.LIVE -> {
                        PrimaryButton("Disconnect", onDisconnect, Modifier.weight(1f))
                        if (ui.mock) SecondaryButton("Simulate error", onSimulateError, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckCard(check: CheckOutcome) {
    Surface(color = AjColors.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AjColors.Border)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("FIRST CONNECTION CHECK", color = AjColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            when (check) {
                is CheckOutcome.Passed -> {
                    Text(check.variant.label, color = AjColors.Ice, fontWeight = FontWeight.SemiBold)
                    Measurement.entries.forEach { m ->
                        val f = check.found[m]
                        if (f == null) {
                            Text("${m.label}: not found", color = AjColors.Coral, fontSize = 13.sp)
                        } else {
                            Text(
                                "${m.label}: ${f.value?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "?"} (${f.command.command})",
                                color = AjColors.Body,
                                fontSize = 13.sp,
                            )
                            Text("raw: ${f.rawData}", color = AjColors.Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    Text(
                        "Compare charge % and temperature with the car's own display. If they look wrong, tap Not now and send me the command log.",
                        color = AjColors.Muted,
                        fontSize = 12.sp,
                    )
                }
                is CheckOutcome.Heard -> {
                    check.traffic.forEach { h ->
                        Text(
                            "${h.protocolLabel}: heard ${h.messages} messages from ${h.senders} modules" + if (h.overflowed) " (more than the adapter could hold)" else "",
                            color = AjColors.Body,
                            fontSize = 13.sp,
                        )
                    }
                    Text(
                        "Only listened; no read request was sent to the car. The messages are in Settings → Car link → Command log. " +
                            "ajNav can't read them yet: copy the log and send it if you want them decoded.",
                        color = AjColors.Muted,
                        fontSize = 12.sp,
                    )
                }
                is CheckOutcome.Stopped -> Text(check.reason, color = AjColors.Coral, fontSize = 13.sp)
                is CheckOutcome.NothingFound -> Text(check.reason, color = AjColors.Coral, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Tile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    noteColor: Color = AjColors.Muted,
    big: Boolean = false,
) {
    Surface(modifier, color = AjColors.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AjColors.Border)) {
        Column(Modifier.padding(14.dp)) {
            Text(label, color = AjColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(
                value,
                color = AjColors.Ice,
                fontSize = if (big) 34.sp else 24.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
            )
            note?.let { Text(it, color = noteColor, fontSize = 11.sp) }
        }
    }
}

@Composable
private fun InfoCard(text: String, button: String, onClick: () -> Unit) {
    Surface(color = AjColors.Pill.copy(alpha = 0.5f), shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, AjColors.Teal)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = AjColors.Ice, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            PrimaryButton(button, onClick)
        }
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = AjColors.Coral, contentColor = AjColors.Darkest),
        shape = RoundedCornerShape(12.dp),
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, modifier = modifier, border = BorderStroke(1.dp, AjColors.Border), shape = RoundedCornerShape(12.dp)) {
        Text(text, color = AjColors.Body)
    }
}
