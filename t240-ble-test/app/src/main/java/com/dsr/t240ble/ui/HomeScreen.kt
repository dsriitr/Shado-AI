package com.dsr.t240ble.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsr.t240ble.AppUi
import com.dsr.t240ble.Format
import com.dsr.t240ble.LinkState
import com.dsr.t240ble.RecPhase
import com.dsr.t240ble.SyncStage
import com.dsr.t240ble.SyncUi

@Composable
fun HomeScreen(s: AppUi, a: Actions, now: Long, contentPadding: PaddingValues) {
    val connected = s.link.state == LinkState.CONNECTED
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(s)
        if (s.lastCrash != null) Banner(
            Icons.Rounded.ErrorOutline,
            "Shado closed unexpectedly last time. The report is in Settings → Diagnostics — please share it.",
            title = "Something went wrong", tone = Tone.WARNING,
        )
        if (s.update.state == com.dsr.t240ble.UpdateState.AVAILABLE) Banner(
            Icons.Rounded.Info, "${s.update.latestName ?: "A new version"} is ready to install.",
            title = "Update available",
            action = { TextButton(onClick = a.downloadUpdate) { Text("Update") } },
        )
        LinkBanner(s, a)
        RecordPanel(s, a, connected)
        SyncPanel(s.sync, now, enabled = connected && s.rec.phase == RecPhase.IDLE, recording = s.rec.phase != RecPhase.IDLE, a = a)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Header(s: AppUi) {
    val d = s.link.device
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Your recorder", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                d.name.ifEmpty { "Recorder" },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(s.link.state)
                if (s.link.state == LinkState.CONNECTED && d.battery != null) {
                    Spacer(Modifier.width(12.dp))
                    BatteryBadge(d.battery)
                }
                val free = d.storageFreeKb
                if (s.link.state == LinkState.CONNECTED && free != null) {
                    Spacer(Modifier.width(12.dp))
                    Text("${Format.size(free * 1024)} free", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LinkBanner(s: AppUi, a: Actions) {
    when (s.link.state) {
        LinkState.BLUETOOTH_OFF -> Banner(
            Icons.Rounded.BluetoothDisabled, "Turn on Bluetooth so your phone can reach the recorder.",
            title = "Bluetooth is off", tone = Tone.WARNING,
            action = { TextButton(onClick = a.enableBluetooth) { Text("Turn on") } },
        )
        LinkState.BLOCKED -> Banner(
            Icons.Rounded.ErrorOutline, s.link.detail ?: "The recorder refused the connection.",
            title = "Can't connect", tone = Tone.ERROR,
            action = { TextButton(onClick = a.retry) { Text("Try again") } },
        )
        LinkState.SEARCHING -> Banner(
            Icons.Rounded.Info,
            "Out of range? The recorder keeps recording on its own. Sync when you're back to bring everything to this phone.",
            title = "Looking for your recorder",
        )
        else -> {}
    }
}

// ---------------------------------------------------------------- recording

@Composable
private fun RecordPanel(s: AppUi, a: Actions, connected: Boolean) {
    val st = LocalStatus.current
    val r = s.rec
    val active = r.phase != RecPhase.IDLE
    val canRecord = connected && !s.sync.running
    Panel {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(8.dp))
            RecordButton(
                phase = r.phase,
                enabled = if (active) connected else canRecord,
                onClick = if (active) a.stopRec else a.startRec,
            )
            Spacer(Modifier.height(16.dp))
            if (active) {
                Text(
                    Format.clock(r.seconds),
                    style = MaterialTheme.typography.displayMedium.merge(TimerStyle),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val paused = r.phase == RecPhase.PAUSED
                    PulsingDot(if (paused) st.warning else st.record, pulse = !paused)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            paused -> "Paused"
                            r.joinedMidway -> "Recording · saving live from here on"
                            else -> "Recording · saving live to this phone"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (r.phase == RecPhase.PAUSED) {
                        OutlinedButton(onClick = a.resumeRec, enabled = connected) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Resume")
                        }
                    } else {
                        OutlinedButton(onClick = a.pauseRec, enabled = connected) {
                            Icon(Icons.Rounded.Pause, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Pause")
                        }
                    }
                    Button(
                        onClick = a.stopRec, enabled = connected,
                        colors = ButtonDefaults.buttonColors(containerColor = st.record, contentColor = Color.White),
                    ) {
                        Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Stop")
                    }
                }
            } else {
                Text(
                    when {
                        canRecord -> "Tap to record"
                        s.sync.running -> "Recording is unavailable while syncing"
                        else -> "Recorder not connected"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        canRecord -> "or press the button on your recorder"
                        s.sync.running -> "Cancel the sync below if you need to record now"
                        else -> "Recordings made on the recorder are kept safe until you sync"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                AnimatedVisibility(r.lastMessage != null, enter = fadeIn(), exit = fadeOut()) {
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        val partial = r.lastMessage?.let { it.contains("incomplete") || it.startsWith("Couldn") } == true
                        Icon(
                            if (partial) Icons.Rounded.Info else Icons.Rounded.CheckCircle, null,
                            tint = if (partial) st.warning else st.success, modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(r.lastMessage ?: "", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun RecordButton(phase: RecPhase, enabled: Boolean, onClick: () -> Unit) {
    val st = LocalStatus.current
    val cs = MaterialTheme.colorScheme
    val active = phase != RecPhase.IDLE
    Box(Modifier.size(196.dp), contentAlignment = Alignment.Center) {
        if (phase == RecPhase.RECORDING) {
            val t = rememberInfiniteTransition(label = "rec")
            for (k in 0..1) {
                val p by t.animateFloat(
                    0f, 1f, infiniteRepeatable(tween(1800, delayMillis = k * 900, easing = LinearEasing)), label = "r$k",
                )
                Box(
                    Modifier.size(140.dp).scale(1f + 0.4f * p).alpha(0.45f * (1f - p))
                        .clip(CircleShape).background(st.record)
                )
            }
        } else if (enabled && !active) {
            Box(Modifier.size(172.dp).clip(CircleShape).background(cs.primary.copy(alpha = 0.10f)))
        }
        val fill = when {
            !enabled -> cs.surfaceVariant
            active -> st.record
            else -> cs.primary
        }
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = fill,
            shadowElevation = if (enabled) 8.dp else 0.dp,
            modifier = Modifier.size(140.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (active) Icons.Rounded.Stop else Icons.Rounded.Mic,
                    contentDescription = if (active) "Stop recording" else "Start recording",
                    tint = when { !enabled -> cs.onSurfaceVariant; active -> Color.White; else -> cs.onPrimary },
                    modifier = Modifier.size(56.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- sync

@Composable
private fun SyncPanel(sync: SyncUi, now: Long, enabled: Boolean, recording: Boolean, a: Actions) {
    val cs = MaterialTheme.colorScheme
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.Sync, cs.primary, cs.primaryContainer)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Sync from recorder", style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        sync.running -> stageLabel(sync)
                        sync.lastSyncedAt != null ->
                            "Last synced ${Format.relative(sync.lastSyncedAt, now)}" +
                                (sync.lastSummary?.let { " · ${it.replaceFirstChar { c -> c.lowercase() }}" } ?: "")
                        else -> "Bring recordings from the recorder to this phone"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (sync.running) {
            val frac = if (sync.totalBytes > 0) (sync.bytes.toFloat() / sync.totalBytes).coerceIn(0f, 1f) else 0f
            if (sync.stage == SyncStage.DOWNLOADING && sync.totalBytes > 0) {
                LinearProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                    trackColor = cs.surfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                val parts = listOfNotNull(
                    "${Format.size(sync.bytes)} of ${Format.size(sync.totalBytes)}",
                    if (sync.kbPerSec >= 0.5) "%.0f KB/s".format(sync.kbPerSec) else null,
                    Format.eta(sync.totalBytes - sync.bytes, sync.kbPerSec),
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape), trackColor = cs.surfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = a.stopSync) { Text("Cancel") }
            }
        } else {
            if (sync.error != null) {
                Banner(Icons.Rounded.ErrorOutline, sync.error, tone = Tone.ERROR)
                Spacer(Modifier.height(12.dp))
            }
            Button(
                onClick = a.startSync,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                contentPadding = PaddingValues(horizontal = 20.dp),
            ) {
                Icon(Icons.Rounded.Sync, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Sync now")
            }
            if (!enabled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (recording) "Finish recording to sync" else "Connect your recorder to sync",
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private fun stageLabel(s: SyncUi) = when (s.stage) {
    SyncStage.PREPARING -> "Getting the recorder ready…"
    SyncStage.LISTING -> "Checking what's on the recorder…"
    SyncStage.DOWNLOADING -> if (s.fileCount > 0) "Downloading ${s.fileIndex} of ${s.fileCount}" else "Downloading…"
    SyncStage.FINISHING -> "Finishing up…"
    SyncStage.IDLE -> "Syncing…"
}
