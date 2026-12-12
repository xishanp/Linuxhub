package com.java.myapplication

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.lotus.liquidglass.LiquidGlassBottomBar
import ai.lotus.liquidglass.LiquidGlassIconButton
import ai.lotus.liquidglass.LiquidGlassScene
import ai.lotus.liquidglass.LiquidGlassSurface
import ai.lotus.liquidglass.LiquidGlassStyle
import ai.lotus.liquidglass.LiquidGlassTab
import ai.lotus.liquidglass.LocalLiquidGlassStyle
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import com.doro.terminal.shell.R

internal val AppleCanvas = Color(0xFFF5F5F7)
internal val AppleSurface = Color(0xFFFFFFFF)
internal val AppleInk = Color(0xFF1D1D1F)
internal val AppleSecondary = Color(0xFF6E6E73)
internal val AppleHairline = Color(0xFFD2D2D7)
internal val AppleTerminal = Color(0xFF111112)

internal enum class AppleDockDestination {
    HOME,
    TERMINAL,
    SETTINGS,
}

/**
 * One recording scene for the entire app. The white page is the refraction source and
 * every glass surface is drawn in the overlay layer by the supplied Liquid Glass AAR.
 */
@Composable
internal fun AppleLiquidGlassScene(
    page: @Composable BoxScope.() -> Unit,
    /**
     * 画在 background 层里的装饰（水印之类）。
     *
     * page 层的玻璃采样的是 background 这一层的底片，所以想要玻璃「透出水印」，
     * 水印必须放在这里；放进 page 层就只是被玻璃盖住，玻璃里还是白的。
     */
    backgroundArt: @Composable BoxScope.() -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AppWallpaper.load(context) }
    LiquidGlassScene(
        modifier = Modifier.fillMaxSize(),
        background = {
            Box(Modifier.fillMaxSize().background(AppleCanvas)) {
                val wallpaper = rememberWallpaperBitmap(AppWallpaper.path)
                if (wallpaper != null) {
                    Image(
                        bitmap = wallpaper,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    // 壁纸上压一层很淡的白纱：字压在图上也读得清，玻璃也不至于糊成一片。
                    Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.28f)))
                } else Canvas(Modifier.fillMaxSize()) {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.White, AppleCanvas, Color.White),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height),
                        )
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = 0.9f), Color.Transparent),
                            center = Offset(size.width * 0.24f, size.height * 0.12f),
                            radius = size.minDimension * 0.72f,
                        ),
                        radius = size.minDimension * 0.72f,
                        center = Offset(size.width * 0.24f, size.height * 0.12f),
                    )
                }
                backgroundArt()
            }
        },
        page = page,
        overlay = overlay,
    )
}

/**
 * 默认背景上的 Husk 六边形 H 标志（用户选了自定义壁纸就不画）。
 *
 * 必须挂在 [AppleLiquidGlassScene] 的 `backgroundArt` 里 —— page 层的玻璃采样的就是
 * background 这一层的底片，挂在 page 里只会被玻璃盖住，玻璃里依然是白的。
 */
@Composable
internal fun HuskWatermark() {
    // 只在「默认背景」下出现：用户一旦选了自己的壁纸，这一层就让位。
    if (AppWallpaper.path != null) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        Image(
            painter = painterResource(R.drawable.husk_mark),
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = -width * 0.14f)
                .size(width * 0.72f)
                .alpha(0.24f),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
internal fun AppleLiquidGlassDock(
    destination: AppleDockDestination,
    onHome: () -> Unit,
    onTerminal: () -> Unit,
    onSettings: () -> Unit,
    onDisplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val suppliedStyle = LocalLiquidGlassStyle.current
    val foreground = if (destination == AppleDockDestination.TERMINAL) Color.White else AppleInk
    val style = suppliedStyle.copy(
        contentColor = foreground,
        lensStrength = 0.58f,
        lensScale = 1.5f,
        rimAlpha = 0.55f,
        spectrumAlpha = 0.16f,
    )
    val tabs = listOf(
        LiquidGlassTab("home", "主页") { tint -> HomeGlyph(tint) },
        LiquidGlassTab("terminal", "终端") { tint -> TerminalGlyph(tint) },
        LiquidGlassTab("settings", "设置") { tint -> SettingsGlyph(tint) },
    )
    val activeKey = when (destination) {
        AppleDockDestination.HOME -> "home"
        AppleDockDestination.TERMINAL -> "terminal"
        AppleDockDestination.SETTINGS -> "settings"
    }

    CompositionLocalProvider(LocalLiquidGlassStyle provides style) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassBottomBar(
                tabs = tabs,
                activeKey = activeKey,
                onSelect = { key ->
                    when (key) {
                        "home" -> onHome()
                        "terminal" -> onTerminal()
                        "settings" -> onSettings()
                    }
                },
                modifier = Modifier.width(232.dp),
                contentColor = foreground,
            )

            LiquidGlassIconButton(
                onClick = onDisplay,
                modifier = Modifier.semantics {
                    contentDescription = "打开桌面"
                    role = Role.Button
                },
                size = 64.dp,
                shape = CircleShape,
                blendAmbient = true,
                veil = 0f,
                shellLens = 24.dp,
                shellHighlightAlpha = 0.90f,
                shellRimAlpha = 0.85f,
                shellSpectrumAlpha = 0f,
                shellElevation = 10.dp,
                pressScaleX = 0.17f,
                pressScaleY = 0.10f,
                lean = 4.dp,
                onPressedChange = {
                    if (it) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
            ) { tint -> DisplayGlyph(tint) }
        }
    }
}

@Composable
private fun HomeGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_home),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(23.dp),
    )
}

@Composable
private fun TerminalGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_terminal),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(23.dp),
    )
}

@Composable
private fun SettingsGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_settings),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(23.dp),
    )
}

@Composable
private fun DisplayGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_display),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(24.dp),
    )
}
