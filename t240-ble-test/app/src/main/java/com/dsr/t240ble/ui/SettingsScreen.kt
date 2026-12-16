package com.dsr.t240ble.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.dsr.t240ble.AppUi
import com.dsr.t240ble.Format
import com.dsr.t240ble.LinkState
import com.dsr.t240ble.UpdateState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton

@Composable
fun SettingsScreen(s: AppUi, a: Actions, contentPadding: PaddingValues, onPairNew: () -> Unit, onDiagnostics: () -> Unit) {
    var confirmForget by remember { mutableStateOf(false) }
    val d = s.link.device
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)

        SectionLabel("Recorder")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Rounded.Mic, cs.primary, cs.primaryContainer)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.name.ifEmpty { "Recorder" }, style = MaterialTheme.typography.titleMedium)
                    Text(d.address, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                StatusPill(s.link.state)
            }
            val known = s.link.state == LinkState.CONNECTED
            Spacer(Modifier.height(12.dp))
            InfoRow("Battery", d.battery?.let { "$it%" } ?: if (known) "—" else "Connect to check")
            InfoRow("Serial number", d.serial ?: "—")
            InfoRow("Firmware", if (d.fwBle != null) "Bluetooth ${d.fwBle} · WiFi ${d.fwWifi}" else "—")
            val total = d.storageTotalKb
            val free = d.storageFreeKb
            if (total != null && free != null && total > 0) {
                InfoRow("Storage", "${Format.size(free * 1024)} free of ${Format.size(total * 1024)}")
                LinearProgressIndicator(
                    progress = { ((total - free).toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(CircleShape),
                    trackColor = cs.surfaceVariant,
                )
            } else InfoRow("Storage", "—")
        }

        SectionLabel("Connection")
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Stay connected in the background", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Keeps saving recordings live to this phone and reconnects on its own, even with the " +
                            "screen off. Shows a small notification while it's on.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(16.dp))
                Switch(checked = s.background, onCheckedChange = a.setBackground)
            }
        }

        SectionLabel("Manage")
        Panel(Modifier) {
            ActionRow(Icons.Rounded.BluetoothSearching, "Pair a different recorder", null, onClick = onPairNew)
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = cs.outlineVariant)
            ActionRow(Icons.Rounded.LinkOff, "Forget this recorder", null, tint = cs.error, onClick = { confirmForget = true })
        }

        SectionLabel("Help")
        Panel {
            ActionRow(Icons.Rounded.Tune, "Diagnostics", "Connection log and advanced tools", onClick = onDiagnostics)
        }

        SectionLabel("App")
        Panel { UpdateRow(s, a) }
        Spacer(Modifier.height(8.dp))
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget this recorder?") },
            text = {
                Text("Shado disconnects and the recorder becomes free to pair with another phone or app. " +
                    "Recordings already on this phone stay here, and nothing is deleted from the recorder.")
            },
            confirmButton = { TextButton(onClick = { confirmForget = false; a.unpair() }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 12.dp),
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = tint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun UpdateRow(s: AppUi, a: Actions) {
    val cs = MaterialTheme.colorScheme
    val u = s.update
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Shado ${s.appVersion}", style = MaterialTheme.typography.titleSmall)
            Text(
                when (u.state) {
                    UpdateState.IDLE -> "Updates install from inside the app"
                    UpdateState.CHECKING -> "Checking for updates…"
                    UpdateState.UP_TO_DATE -> "You're on the latest version"
                    UpdateState.AVAILABLE -> "${u.latestName ?: "A new version"} is available"
                    UpdateState.DOWNLOADING -> "Downloading ${u.latestName ?: "update"}… ${(u.progress * 100).toInt()}%"
                    UpdateState.READY -> u.message ?: "Downloaded — tap Install"
                    UpdateState.ERROR -> u.message ?: "Something went wrong"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (u.state == UpdateState.ERROR) cs.error else cs.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        when (u.state) {
            UpdateState.AVAILABLE -> Button(onClick = a.downloadUpdate) { Text("Update") }
            UpdateState.READY -> Button(onClick = a.installUpdate) { Text("Install") }
            UpdateState.CHECKING, UpdateState.DOWNLOADING -> {}
            else -> OutlinedButton(onClick = a.checkUpdate) { Text("Check") }
        }
    }
    if (u.state == UpdateState.DOWNLOADING) {
        LinearProgressIndicator(
            progress = { u.progress },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(6.dp).clip(CircleShape),
            trackColor = cs.surfaceVariant,
        )
    }
}
