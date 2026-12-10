package io.github.bluebricks7.clairvoyant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFE8793A)
val AccentSoft = Color(0xFFFFB27A)
val Ok = Color(0xFF4ADE80)
val Warn = Color(0xFFFACC15)
val Bad = Color(0xFFF87171)
val Panel = Color(0xFF151518)
val PanelHigh = Color(0xFF1E1E22)

private val scheme =
    darkColorScheme(
        primary = Accent,
        onPrimary = Color(0xFF1A0E05),
        primaryContainer = Color(0xFF3A1F0E),
        onPrimaryContainer = AccentSoft,
        secondary = AccentSoft,
        background = Color(0xFF0B0B0C),
        onBackground = Color(0xFFE6E6E8),
        surface = Color(0xFF0F0F11),
        onSurface = Color(0xFFE6E6E8),
        surfaceVariant = PanelHigh,
        onSurfaceVariant = Color(0xFFA0A0A8),
        error = Bad,
    )

@Composable
fun ClairvoyantTheme(content: @Composable () -> Unit) {
  MaterialTheme(colorScheme = scheme, content = content)
}
