package com.chargesentinel.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF17644B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4EFDF),
    onPrimaryContainer = Color(0xFF123A2B),
    secondary = Color(0xFF4A6256),
    secondaryContainer = Color(0xFFE0EEE5),
    onSecondaryContainer = Color(0xFF193C2D),
    background = Color(0xFFF5F7F3),
    onBackground = Color(0xFF18251F),
    surface = Color(0xFFFCFDF9),
    onSurface = Color(0xFF18251F),
    surfaceVariant = Color(0xFFE5EBE4),
    onSurfaceVariant = Color(0xFF4E6156),
    surfaceContainer = Color(0xFFEAF0E9),
    surfaceContainerHigh = Color(0xFFE4ECE5),
    outline = Color(0xFF738779),
    outlineVariant = Color(0xFFCBD8CD),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9BDDBC),
    onPrimary = Color(0xFF0A3728),
    primaryContainer = Color(0xFF24563F),
    onPrimaryContainer = Color(0xFFCCF6DD),
    secondary = Color(0xFFB7CBBD),
    secondaryContainer = Color(0xFF2C493B),
    onSecondaryContainer = Color(0xFFCBE9D8),
    background = Color(0xFF111A16),
    onBackground = Color(0xFFE6EFE7),
    surface = Color(0xFF19241E),
    onSurface = Color(0xFFE6EFE7),
    surfaceVariant = Color(0xFF27362D),
    onSurfaceVariant = Color(0xFFB8C8BC),
    surfaceContainer = Color(0xFF202D25),
    surfaceContainerHigh = Color(0xFF29392F),
    outline = Color(0xFF8FA092),
    outlineVariant = Color(0xFF394B3F),
)

internal data class StatusColors(
    val warningBackground: Color,
    val warningText: Color,
    val fullBackground: Color,
    val fullText: Color,
)

private val LightStatus = StatusColors(Color(0xFFFCEBD8), Color(0xFF804510), Color(0xFFE9EDE9), Color(0xFF47544D))
private val DarkStatus = StatusColors(Color(0xFF492E18), Color(0xFFF5CB9C), Color(0xFF303934), Color(0xFFD3DDD5))
internal val LocalStatusColors = staticCompositionLocalOf { LightStatus }

@Composable
fun ChargeSentinelTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStatusColors provides if (darkTheme) DarkStatus else LightStatus) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = Typography,
            content = content,
        )
    }
}
