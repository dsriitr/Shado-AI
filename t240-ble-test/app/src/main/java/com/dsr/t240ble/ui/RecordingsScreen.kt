package com.dsr.t240ble.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Slider
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsr.t240ble.AppUi
import com.dsr.t240ble.Format
import com.dsr.t240ble.Recording

@Composable
fun RecordingsScreen(s: AppUi, a: Actions, now: Long, contentPadding: PaddingValues) {
    var confirm by remember { mutableStateOf<Recording?>(null) }
    val list = s.recordings
    val groups = list.groupBy { r -> r.startedAt?.let { Format.day(it, now) } ?: "Earlier" }

    val pl = s.player
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = contentPadding.calculateTopPadding() + 20.dp,
            bottom = contentPadding.calculateBottomPadding() + 20.dp + if (pl.file != null) 96.dp else 0.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Recordings", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                if (list.isEmpty()) "Nothing on this phone yet"
                else "${list.size} on this phone · ${Format.size(list.sumOf { it.bytes })} · " +
                    Format.duration(list.sumOf { it.seconds }) + " of audio",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (list.isEmpty()) {
            item { EmptyRecordings() }
        } else {
            groups.forEach { (day, rows) ->
                item(key = "h_$day") {
                    Text(
                        day, style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }
                item(key = "g_$day") {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column {
                            rows.forEachIndexed { i, r ->
                                if (i > 0) HorizontalDivider(Modifier.padding(start = 72.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                val current = pl.file == r.file
                                RecordingRow(
                                    r, playing = current && pl.playing,
                                    onPlay = { if (current && pl.playing) a.pause() else a.play(r) },
                                    onShare = { a.share(r) }, onDelete = { if (current) a.stopPlay(); confirm = r },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (pl.file != null) PlayerBar(s, a, Modifier.align(Alignment.BottomCenter)
        .padding(start = 12.dp, end = 12.dp, bottom = contentPadding.calculateBottomPadding() + 12.dp))
    }

    confirm?.let { r ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete from this phone?") },
            text = {
                Text("“${r.startedAt?.let { Format.day(it, now) + ", " + Format.timeOfDay(it) } ?: r.file.name}” will be " +
                    "removed from this phone. If it's still on the recorder, the next sync brings it back.")
            },
            confirmButton = { TextButton(onClick = { a.delete(r); confirm = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordingRow(r: Recording, playing: Boolean, onPlay: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val st = LocalStatus.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow
        if (r.partial) IconTile(icon, st.warning, st.warningContainer, 42.dp)
        else IconTile(icon, cs.primary, cs.primaryContainer, 42.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                r.startedAt?.let { Format.timeOfDay(it) } ?: r.file.nameWithoutExtension,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                if (r.partial) "Incomplete · sync to finish"
                else "${Format.duration(r.seconds)} · ${Format.size(r.bytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = if (r.partial) st.warning else cs.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More options", tint = cs.onSurfaceVariant) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Share audio") },
                    leadingIcon = { Icon(Icons.Rounded.Share, null) },
                    onClick = { menu = false; onShare() },
                )
                DropdownMenuItem(
                    text = { Text("Delete from phone") },
                    leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun EmptyRecordings() {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(top = 72.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(Icons.Rounded.LibraryMusic, cs.primary, cs.primaryContainer, 72.dp)
        Spacer(Modifier.height(20.dp))
        Text("No recordings yet", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Recordings land here as you record with the recorder connected, or when you sync.",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PlayerBar(s: AppUi, a: Actions, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val pl = s.player
    val rec = s.recordings.firstOrNull { it.file == pl.file }
    var dragging by remember { mutableStateOf<Float?>(null) }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, shadowElevation = 6.dp) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (pl.playing) a.pause() else rec?.let(a.play) }) {
                    Icon(if (pl.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (pl.playing) "Pause" else "Play")
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        rec?.startedAt?.let { Format.day(it) + ", " + Format.timeOfDay(it) } ?: pl.file?.nameWithoutExtension.orEmpty(),
                        style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    )
                    Text(
                        "${Format.clock(((dragging ?: 0f) * pl.durationSec).toLong().takeIf { dragging != null } ?: pl.positionSec)} / ${Format.clock(pl.durationSec)}",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    )
                }
                IconButton(onClick = a.stopPlay) { Icon(Icons.Rounded.Close, "Close player") }
            }
            Slider(
                value = dragging ?: if (pl.durationSec > 0) (pl.positionSec.toFloat() / pl.durationSec).coerceIn(0f, 1f) else 0f,
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let(a.seek); dragging = null },
                colors = androidx.compose.material3.SliderDefaults.colors(inactiveTrackColor = cs.outline.copy(alpha = 0.5f)),
                modifier = Modifier.padding(horizontal = 8.dp).height(24.dp),
            )
        }
    }
}
