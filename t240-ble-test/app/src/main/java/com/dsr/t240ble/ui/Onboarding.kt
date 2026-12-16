package com.dsr.t240ble.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsr.t240ble.FoundDevice
import com.dsr.t240ble.PairUi

@Composable
fun WelcomeScreen(onStart: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 24.dp),
    ) {
        Spacer(Modifier.weight(1f))
        BrandMark(84.dp)
        Spacer(Modifier.height(28.dp))
        Text("Shado", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Your field recorder, connected to your phone.",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(40.dp))
        Feature(Icons.Rounded.Mic, "Record with one tap", "From the app, or with the button on the recorder.")
        Feature(Icons.Rounded.Sensors, "Live to your phone", "Audio is saved on your phone while it's being recorded.")
        Feature(Icons.Rounded.CloudSync, "Nothing gets lost", "Out of range? The recorder keeps recording. Sync later to catch up.")
        Spacer(Modifier.weight(1.2f))
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Get started") }
    }
}

@Composable
private fun Feature(icon: ImageVector, title: String, body: String) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
        IconTile(icon, cs.primary, cs.primaryContainer, 40.dp)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
fun PermissionScreen(denied: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 24.dp),
    ) {
        Spacer(Modifier.weight(1f))
        IconTile(Icons.Rounded.Bluetooth, cs.primary, cs.primaryContainer, 72.dp)
        Spacer(Modifier.height(28.dp))
        Text("Allow access to\nnearby devices", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            "Shado uses Bluetooth to find your recorder and receive recordings. It never uses your location.",
            style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Notifications, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                "You'll also be asked about notifications, so Shado can show when a recording is live.",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
            )
        }
        if (denied) {
            Spacer(Modifier.height(24.dp))
            Banner(
                Icons.Rounded.ErrorOutline,
                "Without this permission Shado can't talk to the recorder. If the prompt doesn't appear, allow " +
                    "“Nearby devices” in Settings.",
                tone = Tone.WARNING,
            )
        }
        Spacer(Modifier.weight(1.4f))
        Button(onClick = onAllow, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Allow") }
        if (denied) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("Open Settings") }
        }
    }
}

@Composable
fun PairScreen(
    pair: PairUi,
    onScan: () -> Unit,
    onStop: () -> Unit,
    onPick: (FoundDevice) -> Unit,
    onBack: (() -> Unit)?,
    report: String? = null,
    onShareReport: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    DisposableEffect(Unit) {
        onScan()
        onDispose { onStop() }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        ) {
            Text("Find your recorder", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "Switch on your recorder and keep it close to this phone.",
                style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            if (pair.found.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    if (pair.scanning) Radar(size = 168.dp)
                    else Text(
                        "No recorders found.\nMake sure it's on, charged, and not connected to another phone.",
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.found.forEach { d -> FoundRow(d, connecting = pair.connectingTo == d.address,
                        enabled = pair.connectingTo == null, onClick = { onPick(d) }) }
                }
                if (pair.scanning) {
                    Row(Modifier.padding(top = 16.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Still looking…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            }
            if (report != null) {
                Spacer(Modifier.height(16.dp))
                Banner(
                    Icons.Rounded.ErrorOutline,
                    report.lineSequence().drop(2).take(2).joinToString(" ").take(160),
                    title = "Shado hit an error — please share the report", tone = Tone.WARNING,
                    action = { TextButton(onClick = onShareReport) { Text("Share report") } },
                )
            }
            if (pair.error != null) {
                Spacer(Modifier.height(16.dp))
                Banner(Icons.Rounded.ErrorOutline, pair.error, title = "Couldn't pair", tone = Tone.ERROR)
            }
            Spacer(Modifier.height(16.dp))
        }
        Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
            if (!pair.scanning && pair.connectingTo == null) {
                OutlinedButton(onClick = onScan, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Search again") }
                Spacer(Modifier.height(10.dp))
            }
            Text(
                "Paired with the VocMass app? Remove the recorder there first — it can only pair with one app.",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun FoundRow(d: FoundDevice, connecting: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, if (connecting) cs.primary else cs.outlineVariant),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.Mic, cs.primary, cs.primaryContainer)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (connecting) "Connecting…" else "${signalWord(d.rssi)} signal · ${d.address.takeLast(5)}",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
            }
            if (connecting) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            else {
                SignalBars(d.rssi)
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Rounded.ChevronRight, null, tint = cs.onSurfaceVariant)
            }
        }
    }
}

private fun signalWord(rssi: Int) = when {
    rssi >= -55 -> "Excellent"
    rssi >= -67 -> "Good"
    rssi >= -78 -> "Fair"
    else -> "Weak"
}
