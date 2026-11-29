package io.github.lyzio.ajnav.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lyzio.ajnav.core.obd.CommandLog
import io.github.lyzio.ajnav.feature.navigation.ui.theme.AjColors
import io.github.lyzio.ajnav.feature.vehicles.VehicleProfiles
import io.github.lyzio.ajnav.ui.ChoiceRow
import io.github.lyzio.ajnav.ui.Section
import io.github.lyzio.ajnav.vehicle.AdapterPickerDialog
import io.github.lyzio.ajnav.vehicle.CarLinkPermissions
import io.github.lyzio.ajnav.vehicle.CarLinkViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings → Car link: car profile, pair/forget the adapter, and the command log (lock 3). */
@Composable
fun CarLinkSection(viewModel: CarLinkViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val adapter by viewModel.adapter.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val entries by viewModel.log.entries.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (CarLinkPermissions.hasBluetooth(context)) picking = true
        else note = "Bluetooth permission (\"Nearby devices\") is needed to find the adapter."
    }

    Section("Car link (OBD, read-only)") {
        Text("Car profile", color = AjColors.Ice, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        ChoiceRow(
            options = VehicleProfiles.real.map { it to it.displayName },
            selected = VehicleProfiles.real.firstOrNull { it.profileId == profile.profileId } ?: VehicleProfiles.default,
            onSelect = { viewModel.setProfile(it) },
        )
        Spacer(Modifier.height(14.dp))
        Text("Adapter", color = AjColors.Ice, fontWeight = FontWeight.SemiBold)
        Text(adapter?.let { "${it.name} (${it.address})" } ?: "None chosen yet", color = AjColors.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton(if (adapter == null) "Find adapter" else "Choose another") {
                if (CarLinkPermissions.hasBluetooth(context)) picking = true else permissions.launch(CarLinkPermissions.all)
            }
            if (adapter != null) SmallButton("Forget adapter") { viewModel.forgetAdapter() }
        }
        if (adapter != null) {
            Spacer(Modifier.height(6.dp))
            SmallButton("Run the first-connection check again") {
                viewModel.redoCheck()
                note = "The next Connect will be a listen-only check again."
            }
        }
        note?.let { Text(it, color = AjColors.Teal, fontSize = 12.sp) }
        Spacer(Modifier.height(10.dp))
        Text(
            "ajNav never writes to the car. A new car or adapter first gets 30 seconds of pure listening per network type, with nothing sent to the car. " +
                "After that ajNav only sends read requests for charge, battery temperature, voltage and current, and every one passes a fixed whitelist.",
            color = AjColors.Muted,
            fontSize = 12.sp,
        )

        Spacer(Modifier.height(14.dp))
        Text("Command log", color = AjColors.Ice, fontWeight = FontWeight.SemiBold)
        Text("Every command sent (>>) and reply received (<<). Kept in memory until the app closes.", color = AjColors.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        val time = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()) }
        Column(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AjColors.Darkest)
                .verticalScroll(rememberScrollState(), reverseScrolling = true)
                .padding(8.dp),
        ) {
            if (entries.isEmpty()) Text("Empty", color = AjColors.Muted, fontSize = 12.sp)
            entries.takeLast(300).forEach { e ->
                val (arrow, color) = when (e.kind) {
                    CommandLog.Kind.SENT -> ">>" to AjColors.Teal
                    CommandLog.Kind.RECEIVED -> "<<" to AjColors.Body
                    CommandLog.Kind.BLOCKED -> "XX" to AjColors.Coral
                    CommandLog.Kind.NOTE -> "--" to AjColors.Muted
                }
                Text(
                    "${time.format(Date(e.timeMs))} $arrow ${e.text}",
                    color = color,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Copy log") {
                copy(context, viewModel.log.asText { time.format(Date(it)) })
                note = "Command log copied."
            }
            SmallButton("Clear log") { viewModel.log.clear() }
        }
    }

    if (picking) AdapterPickerDialog(viewModel, onDismiss = { picking = false })
}

@Composable
private fun SmallButton(text: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, border = BorderStroke(1.dp, AjColors.Border), shape = RoundedCornerShape(12.dp)) {
        Text(text, color = AjColors.Body, fontSize = 13.sp)
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ajNav command log", text))
}
