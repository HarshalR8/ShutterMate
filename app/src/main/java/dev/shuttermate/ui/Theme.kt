package dev.shuttermate.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

/** True black for OLED screens, near-black cards, blue accents. The app is always dark. */
val OledBlue = darkColorScheme(
    primary = Color(0xFF4DA3FF),
    onPrimary = Color(0xFF001226),
    primaryContainer = Color(0xFF0B2A52),
    onPrimaryContainer = Color(0xFFCFE5FF),
    secondary = Color(0xFF7FB8F5),
    onSecondary = Color(0xFF001226),
    secondaryContainer = Color(0xFF0B2A52),
    onSecondaryContainer = Color(0xFFCFE5FF),
    background = Color.Black,
    onBackground = Color(0xFFE6EBF2),
    surface = Color.Black,
    onSurface = Color(0xFFE6EBF2),
    onSurfaceVariant = Color(0xFF8D98A8),
    surfaceContainerLow = Color(0xFF0A0C10),
    surfaceContainer = Color(0xFF0A0C10),
    surfaceContainerHigh = Color(0xFF0D1015),
    surfaceContainerHighest = Color(0xFF0D1015),
    surfaceVariant = Color(0xFF161B23),
    outline = Color(0xFF2C3646),
    outlineVariant = Color(0xFF1A212C),
)
