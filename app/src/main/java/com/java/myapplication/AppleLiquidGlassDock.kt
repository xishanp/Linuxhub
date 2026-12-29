package com.java.myapplication

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.shapes.Capsule
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.sin

// 颜色都来自 AppPalette 的动态 getter：默认（无自定义壁纸）保持原浅色观感，
// 用户设置暗色壁纸后全应用文字、图标和表面色自动切到高对比版本。

internal enum class AppleDockDestination {
    HOME,
    TERMINAL,
    TRANSFER,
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
    val glassGlow = remember { GlassGlowCoordinator() }
    val gravityAngle = rememberGravityAngle()
    LaunchedEffect(Unit) {
        AppWallpaper.load(context)
        AppAvatar.load(context)
    }
    CompositionLocalProvider(
        LocalGlassGlowCoordinator provides glassGlow,
        LocalGravityAngle provides gravityAngle,
    ) {
    AppleGlassScene(
        background = {
            Box(Modifier.fillMaxSize().background(AppleCanvas)) {
                val wallpaper = rememberWallpaperBitmap(AppWallpaper.path, AppWallpaper.revision)
                if (wallpaper != null) {
                    Image(
                        bitmap = wallpaper,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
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
    val backdrop = LocalGlassBackdrop.current ?: return
    val haptic = LocalHapticFeedback.current
    val isLightTheme = !AppPalette.darkBackdrop && destination != AppleDockDestination.TERMINAL
    val foreground = if (isLightTheme) AppleInk else Color.White
    val selectedIndex = when (destination) {
        AppleDockDestination.HOME -> 0
        AppleDockDestination.TERMINAL -> 1
        AppleDockDestination.TRANSFER,
        AppleDockDestination.SETTINGS -> 2
    }

    // 官方 LiquidBottomTabs 的 LaunchedEffect 会长期持有 onTabSelected，
    // 所以这里用 rememberUpdatedState + 稳定 lambda，避免捕获旧页面状态。
    val currentDestination = rememberUpdatedState(destination)
    val currentHaptic = rememberUpdatedState(haptic)
    val currentOnHome = rememberUpdatedState(onHome)
    val currentOnTerminal = rememberUpdatedState(onTerminal)
    val currentOnSettings = rememberUpdatedState(onSettings)
    val onTabSelected = remember {
        { index: Int ->
            if (index != currentDestination.value.ordinal) {
                currentHaptic.value.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                when (index) {
                    0 -> currentOnHome.value()
                    1 -> currentOnTerminal.value()
                    2 -> currentOnSettings.value()
                }
            }
        }
    }
    val selectedIndexState = rememberUpdatedState(selectedIndex)
    val selectedTabIndex = remember { { selectedIndexState.value } }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiquidBottomTabs(
            selectedTabIndex = selectedTabIndex,
            onTabSelected = onTabSelected,
            backdrop = backdrop,
            tabsCount = 3,
            isLightTheme = isLightTheme,
            modifier = Modifier.width(232.dp),
        ) {
            LiquidBottomTab(
                onClick = { onTabSelected(0) },
                modifier = Modifier.semantics {
                    selected = destination == AppleDockDestination.HOME
                },
            ) {
                DockTabItem(
                    outlineIcon = R.drawable.ic_msg_home,
                    filledIcon = R.drawable.ic_msg_home_filled,
                    selected = destination == AppleDockDestination.HOME,
                    contentColor = foreground,
                )
            }
            LiquidBottomTab(
                onClick = { onTabSelected(1) },
                modifier = Modifier.semantics {
                    selected = destination == AppleDockDestination.TERMINAL
                },
            ) {
                DockTabItem(
                    outlineIcon = R.drawable.ic_msg_terminal,
                    filledIcon = R.drawable.ic_msg_terminal_filled,
                    selected = destination == AppleDockDestination.TERMINAL,
                    contentColor = foreground,
                )
            }
            LiquidBottomTab(
                onClick = { onTabSelected(2) },
                modifier = Modifier.semantics {
                    selected = destination == AppleDockDestination.SETTINGS
                },
            ) {
                DockTabItem(
                    outlineIcon = R.drawable.ic_msg_settings,
                    filledIcon = R.drawable.ic_msg_settings_filled,
                    selected = destination == AppleDockDestination.SETTINGS,
                    contentColor = foreground,
                )
            }
        }

        LiquidDisplayButton(
            backdrop = backdrop,
            isLightTheme = isLightTheme,
            contentColor = foreground,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onDisplay()
            },
        )
    }
}

@Composable
private fun DockTabItem(
    outlineIcon: Int,
    filledIcon: Int,
    selected: Boolean,
    contentColor: Color,
) {
    Icon(
        painter = painterResource(if (selected) filledIcon else outlineIcon),
        contentDescription = null,
        tint = contentColor,
        modifier = Modifier.size(24.dp),
    )
}

/**
 * 右侧「打开桌面」圆钮：与左菜单栏共用同一套上游玻璃配方，
 * 只把形状从胶囊换成 64dp 圆形。
 */
@Composable
private fun LiquidDisplayButton(
    backdrop: com.kyant.backdrop.Backdrop,
    isLightTheme: Boolean,
    contentColor: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "dock_display_scale",
    )
    val containerColor =
        if (isLightTheme) Color(0xFFFAFAFA).copy(0.4f)
        else Color(0xFF121212).copy(0.4f)

    Box(
        modifier = Modifier
            .size(64.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = {
                    vibrancy()
                    blur(8f.dp.toPx())
                    lens(24f.dp.toPx(), 24f.dp.toPx())
                },
                onDrawSurface = { drawRect(containerColor) },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = tr(R.string.final_dock_open_desktop)
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        DisplayGlyph(contentColor)
    }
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
