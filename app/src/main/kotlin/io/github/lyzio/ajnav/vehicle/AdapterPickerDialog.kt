package io.github.lyzio.ajnav.vehicle

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lyzio.ajnav.feature.navigation.ui.theme.AjColors

/** Lists Bluetooth LE devices nearby; the user picks the OBDLink CX. Nothing is sent to any device. */
@Composable
fun AdapterPickerDialog(viewModel: CarLinkViewModel, onDismiss: () -> Unit) {
    val scan by viewModel.scan.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.startScan() }
    AlertDialog(
        onDismissRequest = {
            viewModel.stopScan()
            onDismiss()
        },
        containerColor = AjColors.Card,
        title = { Text("Choose your adapter", color = AjColors.Ice) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Plug the OBDLink CX into the car and switch the car on. ajNav only lists devices here; it connects when you tap Connect on the Dashboard.",
                    color = AjColors.Body,
                    fontSize = 13.sp,
                )
                when (val s = scan) {
                    is ScanState.Failed -> Text(s.message, color = AjColors.Coral)
                    ScanState.Idle -> TextButton(onClick = viewModel::startScan) { Text("Search again", color = AjColors.Teal) }
                    is ScanState.Scanning -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = AjColors.Teal, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Searching…", color = AjColors.Muted, fontSize = 13.sp)
                        }
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(s.found, key = { it.address }) { a ->
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.choose(a).invokeOnCompletion { onDismiss() } }
                                        .padding(vertical = 10.dp),
                                ) {
                                    Text(
                                        a.name,
                                        color = if (a.looksLikeObdLink) AjColors.Teal else AjColors.Ice,
                                        fontWeight = if (a.looksLikeObdLink) FontWeight.Bold else FontWeight.Normal,
                                    )
                                    Text("${a.address} · signal ${a.rssi} dBm", color = AjColors.Muted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                viewModel.stopScan()
                onDismiss()
            }) { Text("Close", color = AjColors.Teal) }
        },
    )
}
