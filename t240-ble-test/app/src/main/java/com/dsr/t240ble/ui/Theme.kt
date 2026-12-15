package com.dsr.t240ble.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Brand: indigo. Red is reserved for recording so it always means "live".
private val Indigo = Color(0xFF4338CA)
private val IndigoLight = Color(0xFFA5B4FC)

private val Light = lightColorScheme(
    primary = Indigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6E8FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF55597A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7E8F2),
    onSecondaryContainer = Color(0xFF1B1D2E),
    background = Color(0xFFF7F7FA),
    onBackground = Color(0xFF12131C),
    surface = Color(0xFFF7F7FA),
    onSurface = Color(0xFF12131C),
    surfaceVariant = Color(0xFFECEDF3),
    onSurfaceVariant = Color(0xFF5A5E70),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF1F2F7),
    surfaceContainerHigh = Color(0xFFEBECF2),
    surfaceContainerHighest = Color(0xFFE4E5ED),
    outline = Color(0xFFC9CBD6),
    outlineVariant = Color(0xFFE3E4EB),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E4),
    onErrorContainer = Color(0xFF5C0A0A),
)

private val Dark = darkColorScheme(
    primary = IndigoLight,
    onPrimary = Color(0xFF1E1B4B),
    primaryContainer = Color(0xFF2E2A6B),
    onPrimaryContainer = Color(0xFFE0E3FF),
    secondary = Color(0xFFC3C5DD),
    onSecondary = Color(0xFF2C2F42),
    secondaryContainer = Color(0xFF2A2C3B),
    onSecondaryContainer = Color(0xFFE0E1F0),
    background = Color(0xFF0E0F14),
    onBackground = Color(0xFFE6E7EF),
    surface = Color(0xFF0E0F14),
    onSurface = Color(0xFFE6E7EF),
    surfaceVariant = Color(0xFF22242E),
    onSurfaceVariant = Color(0xFFA6A9BA),
    surfaceContainerLowest = Color(0xFF0A0B0F),
    surfaceContainerLow = Color(0xFF16171E),
    surfaceContainer = Color(0xFF1A1B23),
    surfaceContainerHigh = Color(0xFF22232C),
    surfaceContainerHighest = Color(0xFF2B2D37),
    outline = Color(0xFF44475A),
    outlineVariant = Color(0xFF2C2E3A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF4A1414),
    onErrorContainer = Color(0xFFFFDAD6),
)

/** Status colours the Material scheme has no slot for. */
@Immutable
data class StatusColors(
    val record: Color,
    val recordContainer: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

private val LightStatus = StatusColors(
    record = Color(0xFFE11D48),
    recordContainer = Color(0xFFFFE4EA),
    success = Color(0xFF0E9F6E),
    successContainer = Color(0xFFDDF5EA),
    warning = Color(0xFFB45309),
    warningContainer = Color(0xFFFFF1D6),
    onWarningContainer = Color(0xFF5A2A02),
)

private val DarkStatus = StatusColors(
    record = Color(0xFFF43F5E),
    recordContainer = Color(0xFF3D1520),
    success = Color(0xFF4ADE9B),
    successContainer = Color(0xFF12301F),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF3A2A08),
    onWarningContainer = Color(0xFFFFE6B0),
)

val LocalStatus = staticCompositionLocalOf { LightStatus }

private val ShadoType = Typography().let { t ->
    t.copy(
        displayLarge = t.displayLarge.copy(fontWeight = FontWeight.Light, letterSpacing = (-1).sp),
        displayMedium = t.displayMedium.copy(fontWeight = FontWeight.Light, letterSpacing = (-0.5).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Tabular figures so a running timer doesn't jitter. */
val TimerStyle = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Light)

private val ShadoShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun ShadoTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStatus provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            typography = ShadoType,
            shapes = ShadoShapes,
            content = content,
        )
    }
}
