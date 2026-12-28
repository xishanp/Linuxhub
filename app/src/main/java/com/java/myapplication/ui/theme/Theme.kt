package com.java.myapplication.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.java.myapplication.AppPalette

private val AppleLightColorScheme = lightColorScheme(
    primary = Color(0xFF1D1D1F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8E8ED),
    onPrimaryContainer = Color(0xFF1D1D1F),
    secondary = Color(0xFF6E6E73),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF2F2F7),
    onSecondaryContainer = Color(0xFF1D1D1F),
    tertiary = Color(0xFF3A3A3C),
    onTertiary = Color.White,
    background = Color(0xFFF5F5F7),
    onBackground = Color(0xFF1D1D1F),
    surface = Color.White,
    onSurface = Color(0xFF1D1D1F),
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = Color(0xFF6E6E73),
    outline = Color(0xFFD2D2D7),
    error = Color(0xFFD70015),
)

private val AppleDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF5F5F7),
    onPrimary = Color(0xFF17171A),
    primaryContainer = Color(0xFF2C2C31),
    onPrimaryContainer = Color(0xFFF5F5F7),
    secondary = Color(0xFFB6B6BF),
    onSecondary = Color(0xFF17171A),
    secondaryContainer = Color(0xFF2C2C31),
    onSecondaryContainer = Color(0xFFF5F5F7),
    tertiary = Color(0xFFE0E0E6),
    onTertiary = Color(0xFF17171A),
    background = Color(0xFF111114),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF1C1C21),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF2A2A30),
    onSurfaceVariant = Color(0xFFB6B6BF),
    outline = Color(0xFF484850),
    error = Color(0xFFFF7A85),
)

@Composable
fun MyApplicationTheme(content: @Composable () -> Unit) {
    val darkBackdrop = AppPalette.darkBackdrop
    MaterialTheme(
        colorScheme = if (darkBackdrop) AppleDarkColorScheme else AppleLightColorScheme,
        typography = Typography,
        content = content
    )
}
