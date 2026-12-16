package com.dsr.t240ble.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsr.t240ble.AppUi
import com.dsr.t240ble.LinkState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(s: AppUi, a: Actions, onBack: () -> Unit) {
    var raw by remember { mutableStateOf("") }
    var addr by remember { mutableStateOf(s.support.address) }
    val connected = s.link.state == LinkState.CONNECTED
    val cs = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = { IconButton(onClick = a.shareLog) { Icon(Icons.Rounded.Share, "Share log") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = cs.background),
            )
        },
        containerColor = cs.background,
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = pad.calculateTopPadding() + 4.dp,
                bottom = pad.calculateBottomPadding() + 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (s.lastCrash != null) item {
                Panel(container = cs.errorContainer) {
                    Text("Last crash", style = MaterialTheme.typography.titleMedium, color = cs.onErrorContainer)
                    Text("Tap the share icon above to send this with the log.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer)
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(s.lastCrash.lines().take(40).joinToString("\n"), fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp, lineHeight = 14.sp, color = cs.onErrorContainer)
                    }
                }
            }
            item {
                Panel {
                    Text("Live support", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Sends this log to a computer on the same WiFi and lets it run the tools below. " +
                            "No audio is sent. Turns itself off after an hour.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = addr, onValueChange = { addr = it },
                            label = { Text("Computer address") },
                            placeholder = { Text("10.94.147.107:8780") },
                            singleLine = true, enabled = !s.support.on,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        if (s.support.on) FilledTonalButton(onClick = a.stopSupport) { Text("Stop") }
                        else androidx.compose.material3.Button(onClick = { a.startSupport(addr) }, enabled = addr.isNotBlank()) { Text("Start") }
                    }
                    if (s.support.status.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            s.support.status + if (s.support.on) " · ${s.support.sent} lines sent" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (s.support.status.startsWith("Can't")) cs.error else cs.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Panel {
                    Text("Tools", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (connected) "For troubleshooting. Field use doesn't need any of these."
                        else "Connect the recorder to use these.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    ToolButton(Icons.Rounded.Usb, "Enable USB disk mode", connected, a.usbDisk)
                    ToolButton(Icons.Rounded.WifiTethering, "Open the recorder's WiFi hotspot", connected, a.wifiHotspot)
                    ToolButton(Icons.Rounded.Wifi, "Pull recordings over WiFi (experimental)", connected, a.wifiPull)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = a.wifiSocket) { Text("Connect socket") }
                        TextButton(onClick = a.wifiStop) { Text("Stop WiFi") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = raw, onValueChange = { raw = it },
                            label = { Text("Raw command (hex)") },
                            placeholder = { Text("01 09 00") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(onClick = { a.sendRaw(raw) }, enabled = connected && raw.isNotBlank()) { Text("Send") }
                    }
                }
            }
            item {
                Text("Connection log", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            }
            item {
                Panel(container = cs.surfaceContainer) {
                    val lines = s.log.takeLast(400).asReversed()
                    if (lines.isEmpty()) {
                        Text("Nothing logged yet.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    SelectionContainer {
                        Column {
                            lines.forEachIndexed { i, l ->
                                if (i > 0) HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                                Text(l, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                                    modifier = Modifier.padding(vertical = 4.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Icon(icon, null)
        Spacer(Modifier.width(10.dp))
        Text(label, modifier = Modifier.weight(1f))
    }
}
