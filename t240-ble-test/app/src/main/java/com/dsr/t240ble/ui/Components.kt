package com.dsr.t240ble.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Battery0Bar
import androidx.compose.material.icons.rounded.Battery2Bar
import androidx.compose.material.icons.rounded.Battery4Bar
import androidx.compose.material.icons.rounded.Battery6Bar
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dsr.t240ble.LinkState

/** Card surface used throughout: white on the tinted background, hairline border. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = container,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(20.dp), content = content)
    }
}

/** Coloured dot + label describing the link. The dot pulses while waiting. */
@Composable
fun StatusPill(state: LinkState, modifier: Modifier = Modifier) {
    val s = LocalStatus.current
    val (label, color, pulse) = when (state) {
        LinkState.CONNECTED -> Triple("Connected", s.success, false)
        LinkState.CONNECTING -> Triple("Connecting", MaterialTheme.colorScheme.primary, true)
        LinkState.SEARCHING -> Triple("Searching", s.warning, true)
        LinkState.BLUETOOTH_OFF -> Triple("Bluetooth off", MaterialTheme.colorScheme.onSurfaceVariant, false)
        LinkState.BLOCKED -> Triple("Needs attention", MaterialTheme.colorScheme.error, false)
        LinkState.NO_PERMISSION -> Triple("Permission needed", MaterialTheme.colorScheme.error, false)
        LinkState.NO_DEVICE -> Triple("Not paired", MaterialTheme.colorScheme.onSurfaceVariant, false)
    }
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulsingDot(color, pulse)
        Spacer(Modifier.width(7.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun PulsingDot(color: Color, pulse: Boolean, size: Dp = 8.dp) {
    val a = if (pulse) {
        val t = rememberInfiniteTransition(label = "dot")
        val v by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "a")
        v
    } else 1f
    Box(Modifier.size(size).alpha(a).clip(CircleShape).background(color))
}

@Composable
fun BatteryBadge(pct: Int, modifier: Modifier = Modifier) {
    val s = LocalStatus.current
    val icon = when {
        pct >= 90 -> Icons.Rounded.BatteryFull
        pct >= 60 -> Icons.Rounded.Battery6Bar
        pct >= 35 -> Icons.Rounded.Battery4Bar
        pct >= 15 -> Icons.Rounded.Battery2Bar
        else -> Icons.Rounded.Battery0Bar
    }
    val tint = if (pct < 15) MaterialTheme.colorScheme.error else if (pct < 30) s.warning
        else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(3.dp))
        Text("$pct%", style = MaterialTheme.typography.labelLarge, color = tint)
    }
}

/** Rounded-square icon tile. */
@Composable
fun IconTile(icon: ImageVector, tint: Color, container: Color, size: Dp = 44.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(container),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.5f)) }
}

/** Full-width message strip: info, warning or error. */
@Composable
fun Banner(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    tone: Tone = Tone.INFO,
    action: (@Composable () -> Unit)? = null,
) {
    val s = LocalStatus.current
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        Tone.INFO -> cs.secondaryContainer to cs.onSecondaryContainer
        Tone.WARNING -> s.warningContainer to s.onWarningContainer
        Tone.ERROR -> cs.errorContainer to cs.onErrorContainer
        Tone.SUCCESS -> s.successContainer to cs.onSurface
    }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = bg) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp).padding(top = 1.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    if (title != null) {
                        Text(title, style = MaterialTheme.typography.titleSmall, color = fg)
                        Spacer(Modifier.height(2.dp))
                    }
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = fg.copy(alpha = 0.9f))
                }
            }
            if (action != null) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) { action() }
            }
        }
    }
}

enum class Tone { INFO, WARNING, ERROR, SUCCESS }

/** Four bars for scan results, from RSSI. */
@Composable
fun SignalBars(rssi: Int, modifier: Modifier = Modifier) {
    val level = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -78 -> 2
        else -> 1
    }
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.outlineVariant
    Row(modifier.height(16.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..4) {
            Box(Modifier.width(4.dp).height((4 * i).dp).clip(RoundedCornerShape(1.dp)).background(if (i <= level) on else off))
        }
    }
}

/** The waveform brand mark on a gradient tile. */
@Composable
fun BrandMark(size: Dp = 72.dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(Brush.linearGradient(listOf(Color(0xFF5B4FE6), Color(0xFF312E81)))),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(size * 0.07f)) {
            for (h in listOf(0.18f, 0.42f, 0.62f, 0.42f, 0.18f)) {
                Box(Modifier.width(size * 0.075f).height(size * h).clip(CircleShape).background(Color.White))
            }
        }
    }
}

/** Animated concentric rings, for "searching". */
@Composable
fun Radar(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, size: Dp = 140.dp) {
    val t = rememberInfiniteTransition(label = "radar")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "p")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        for (k in 0..2) {
            val f = (p + k / 3f) % 1f
            Box(
                Modifier
                    .size(size * (0.35f + 0.65f * f))
                    .alpha(1f - f)
                    .border(2.dp, color.copy(alpha = 0.55f), CircleShape)
            )
        }
        Box(Modifier.size(size * 0.3f).clip(CircleShape).background(color.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.BluetoothSearching, null, tint = color, modifier = Modifier.size(size * 0.16f))
        }
    }
}
