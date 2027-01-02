package com.java.myapplication.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.java.myapplication.AppPalette
import com.java.myapplication.AppThemeColor
import com.java.myapplication.AppThemeMode
import com.java.myapplication.AppUiPreferences
import com.java.myapplication.AppUiStyle
import com.java.myapplication.LocalAppUiStyle
import kotlin.math.max
import kotlin.math.min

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
    when (AppUiPreferences.uiStyle) {
        AppUiStyle.Material3 -> {
            val context = LocalContext.current
            val isDark = when (AppUiPreferences.themeMode) {
                AppThemeMode.System -> isSystemInDarkTheme()
                AppThemeMode.Light -> false
                AppThemeMode.Dark -> true
            }
            val colorScheme = rememberMaterial3ColorScheme(
                context = context,
                dark = isDark,
                palette = AppUiPreferences.themeColor,
            )
            // 页面里大量文字/图标仍复用 AppleInk / AppleSecondary 这些语义 getter；
            // M3 模式把它们统一映射到当前 Material ColorScheme，避免两套颜色打架。
            SideEffect { AppPalette.applyMaterial3(colorScheme, isDark) }
            CompositionLocalProvider(LocalAppUiStyle provides AppUiStyle.Material3) {
                MaterialTheme(
                    colorScheme = colorScheme,
                    typography = Typography,
                    content = content,
                )
            }
        }

        AppUiStyle.LiquidGlass -> {
            val darkBackdrop = AppPalette.darkBackdrop
            SideEffect { AppPalette.clearMaterial3() }
            CompositionLocalProvider(LocalAppUiStyle provides AppUiStyle.LiquidGlass) {
                MaterialTheme(
                    colorScheme = if (darkBackdrop) AppleDarkColorScheme else AppleLightColorScheme,
                    typography = Typography,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun rememberMaterial3ColorScheme(
    context: android.content.Context,
    dark: Boolean,
    palette: AppThemeColor,
): ColorScheme = remember(context, dark, palette) {
    val canDynamic = palette == AppThemeColor.Dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (canDynamic) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        buildSeededColorScheme(Color(palette.seedArgb), dark)
    }
}

/**
 * 没有 MaterialKolor 依赖时，用种子色生成一套稳定的 M3 色调表。
 * 关键是“像 M3”，不是去复刻 Pixel 的每一级精确色值：角色齐、明暗对、容器有层次。
 */
private fun buildSeededColorScheme(seed: Color, dark: Boolean): ColorScheme {
    val tertiarySeed = shiftHue(seed, 58f)
    return if (!dark) {
        val primary = seed.m3Tone(40, 0.90f)
        val primaryContainer = seed.m3Tone(90, 0.42f)
        val secondary = seed.m3Tone(40, 0.34f)
        val secondaryContainer = seed.m3Tone(90, 0.28f)
        val tertiary = tertiarySeed.m3Tone(40, 0.70f)
        val tertiaryContainer = tertiarySeed.m3Tone(90, 0.38f)
        val background = seed.m3Tone(98, 0.05f)
        val onSurface = seed.m3Tone(10, 0.24f)
        val surfaceVariant = seed.m3Tone(90, 0.14f)
        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = primaryContainer,
            onPrimaryContainer = seed.m3Tone(10, 0.64f),
            inversePrimary = seed.m3Tone(80, 0.78f),
            secondary = secondary,
            onSecondary = Color.White,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = seed.m3Tone(10, 0.42f),
            tertiary = tertiary,
            onTertiary = Color.White,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = tertiarySeed.m3Tone(10, 0.56f),
            background = background,
            onBackground = onSurface,
            surface = background,
            onSurface = onSurface,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = seed.m3Tone(30, 0.20f),
            surfaceTint = primary,
            inverseSurface = seed.m3Tone(20, 0.22f),
            inverseOnSurface = seed.m3Tone(95, 0.08f),
            error = Color(0xFFB3261E),
            onError = Color.White,
            errorContainer = Color(0xFFF9DEDC),
            onErrorContainer = Color(0xFF410E0B),
            outline = seed.m3Tone(50, 0.14f),
            outlineVariant = seed.m3Tone(80, 0.11f),
            scrim = Color.Black,
            surfaceBright = seed.m3Tone(98, 0.05f),
            surfaceDim = seed.m3Tone(87, 0.10f),
            surfaceContainerLowest = seed.m3Tone(100, 0.03f),
            surfaceContainerLow = seed.m3Tone(96, 0.06f),
            surfaceContainer = seed.m3Tone(94, 0.08f),
            surfaceContainerHigh = seed.m3Tone(92, 0.10f),
            surfaceContainerHighest = seed.m3Tone(90, 0.12f),
        )
    } else {
        val primary = seed.m3Tone(80, 0.76f)
        val primaryContainer = seed.m3Tone(30, 0.54f)
        val secondary = seed.m3Tone(80, 0.30f)
        val secondaryContainer = seed.m3Tone(30, 0.34f)
        val tertiary = tertiarySeed.m3Tone(80, 0.60f)
        val tertiaryContainer = tertiarySeed.m3Tone(30, 0.46f)
        val background = seed.m3Tone(6, 0.24f)
        val onSurface = seed.m3Tone(90, 0.08f)
        val surfaceVariant = seed.m3Tone(30, 0.18f)
        darkColorScheme(
            primary = primary,
            onPrimary = seed.m3Tone(20, 0.72f),
            primaryContainer = primaryContainer,
            onPrimaryContainer = seed.m3Tone(90, 0.36f),
            inversePrimary = seed.m3Tone(40, 0.90f),
            secondary = secondary,
            onSecondary = seed.m3Tone(20, 0.42f),
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = seed.m3Tone(90, 0.28f),
            tertiary = tertiary,
            onTertiary = tertiarySeed.m3Tone(20, 0.60f),
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = tertiarySeed.m3Tone(90, 0.30f),
            background = background,
            onBackground = onSurface,
            surface = background,
            onSurface = onSurface,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = seed.m3Tone(80, 0.16f),
            surfaceTint = primary,
            inverseSurface = seed.m3Tone(90, 0.10f),
            inverseOnSurface = seed.m3Tone(20, 0.30f),
            error = Color(0xFFF2B8B5),
            onError = Color(0xFF601410),
            errorContainer = Color(0xFF8C1D18),
            onErrorContainer = Color(0xFFF9DEDC),
            outline = seed.m3Tone(60, 0.14f),
            outlineVariant = seed.m3Tone(30, 0.16f),
            scrim = Color.Black,
            surfaceBright = seed.m3Tone(24, 0.28f),
            surfaceDim = seed.m3Tone(6, 0.24f),
            surfaceContainerLowest = seed.m3Tone(4, 0.24f),
            surfaceContainerLow = seed.m3Tone(10, 0.24f),
            surfaceContainer = seed.m3Tone(12, 0.24f),
            surfaceContainerHigh = seed.m3Tone(17, 0.24f),
            surfaceContainerHighest = seed.m3Tone(22, 0.24f),
        )
    }
}

private fun Color.m3Tone(tone: Int, saturationScale: Float): Color {
    val targetValue = when {
        tone <= 10 -> 0.08f + tone * 0.007f
        tone <= 40 -> 0.15f + (tone - 10) / 30f * 0.34f
        tone <= 80 -> 0.49f + (tone - 40) / 40f * 0.39f
        else -> 0.88f + (tone - 80) / 20f * 0.11f
    }.coerceIn(0f, 1f)

    val maxChannel = max(red, max(green, blue))
    val minChannel = min(red, min(green, blue))
    val delta = maxChannel - minChannel
    val hue = when {
        delta <= 0.0001f -> 0f
        maxChannel == red -> 60f * (((green - blue) / delta) % 6f)
        maxChannel == green -> 60f * (((blue - red) / delta) + 2f)
        else -> 60f * (((red - green) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val originalSat = if (maxChannel <= 0.0001f) 0f else delta / maxChannel
    val saturation = (originalSat * saturationScale).coerceIn(0f, 1f)
    return Color.hsv(hue, saturation, targetValue)
}

private fun shiftHue(color: Color, degrees: Float): Color {
    val maxChannel = max(color.red, max(color.green, color.blue))
    val minChannel = min(color.red, min(color.green, color.blue))
    val delta = maxChannel - minChannel
    val hue = when {
        delta <= 0.0001f -> 0f
        maxChannel == color.red -> 60f * (((color.green - color.blue) / delta) % 6f)
        maxChannel == color.green -> 60f * (((color.blue - color.red) / delta) + 2f)
        else -> 60f * (((color.red - color.green) / delta) + 4f)
    }
    val saturation = if (maxChannel <= 0.0001f) 0f else delta / maxChannel
    return Color.hsv((hue + degrees + 360f) % 360f, saturation, maxChannel)
}
