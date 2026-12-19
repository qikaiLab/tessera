package com.tessera.mobile.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.tessera.mobile.data.ThemeMode

// Single Tessera brand theme: calm Pine Green accent with clean Light & Dark surfaces.
private val PinePrimaryLight = Color(0xFF2D7A64)
private val PineOnPrimaryLight = Color(0xFFFFFFFF)
private val PineContainerLight = Color(0xFFD5EDE5)
private val PineOnContainerLight = Color(0xFF0E382B)

private val PinePrimaryDark = Color(0xFF6BC2A7)
private val PineOnPrimaryDark = Color(0xFF07382A)
private val PineContainerDark = Color(0xFF1A4F40)
private val PineOnContainerDark = Color(0xFFD5EDE5)

private val TerracottaAccentLight = Color(0xFFD9774A)
private val TerracottaAccentDark = Color(0xFFF09B74)

private val LightColors = lightColorScheme(
    primary = PinePrimaryLight,
    onPrimary = PineOnPrimaryLight,
    primaryContainer = PineContainerLight,
    onPrimaryContainer = PineOnContainerLight,
    secondary = Color(0xFF4C635B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE8DE),
    onSecondaryContainer = Color(0xFF092019),
    tertiary = TerracottaAccentLight,
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF7F8F7),
    onBackground = Color(0xFF191C1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF191C1B),
    surfaceVariant = Color(0xFFEBF0EE),
    onSurfaceVariant = Color(0xFF495450),
    outline = Color(0xFFC5CFCB),
    outlineVariant = Color(0xFFE0E6E3),
    error = Color(0xFFC44242),
    onError = Color(0xFFFFFFFF)
)

private val DarkColors = darkColorScheme(
    primary = PinePrimaryDark,
    onPrimary = PineOnPrimaryDark,
    primaryContainer = PineContainerDark,
    onPrimaryContainer = PineOnContainerDark,
    secondary = Color(0xFFB2CCC2),
    onSecondary = Color(0xFF1E352D),
    secondaryContainer = Color(0xFF344C43),
    onSecondaryContainer = Color(0xFFCEE8DE),
    tertiary = TerracottaAccentDark,
    onTertiary = Color(0xFF451905),
    background = Color(0xFF111413),
    onBackground = Color(0xFFE2E6E4),
    surface = Color(0xFF191D1B),
    onSurface = Color(0xFFE2E6E4),
    surfaceVariant = Color(0xFF242B28),
    onSurfaceVariant = Color(0xFFB3BEB9),
    outline = Color(0xFF44504B),
    outlineVariant = Color(0xFF2D3532),
    error = Color(0xFFF28B82),
    onError = Color(0xFF5C1414)
)

@Composable
fun TesseraTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
