package com.java.myapplication

import ai.lotus.liquidglass.LiquidGlassIconButton
import ai.lotus.liquidglass.LiquidGlassStyle
import ai.lotus.liquidglass.LocalLiquidGlassBackdrop
import ai.lotus.liquidglass.LocalLiquidGlassStyle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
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
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.doro.terminal.shell.R
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.sin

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
    val glassGlow = remember { GlassGlowCoordinator() }
    LaunchedEffect(Unit) { AppWallpaper.load(context) }
    CompositionLocalProvider(LocalGlassGlowCoordinator provides glassGlow) {
    AppleGlassScene(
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
    val onPressHaptic = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val switchToState = rememberUpdatedState<(AppleDockDestination) -> Unit> { target ->
        when (target) {
            AppleDockDestination.HOME -> onHome()
            AppleDockDestination.TERMINAL -> onTerminal()
            AppleDockDestination.SETTINGS -> onSettings()
        }
    }
    var glowCenter by remember { mutableStateOf<Offset?>(null) }
    var glowPressed by remember { mutableStateOf(false) }
    var glowLongPressed by remember { mutableStateOf(false) }
    var previewDestination by remember { mutableStateOf<AppleDockDestination?>(null) }
    val visuallySelectedDestination = previewDestination ?: destination
    val glowCoordinator = LocalGlassGlowCoordinator.current
    val dockGlowToken = remember { Any() }
    val openDesktopGlowState = rememberGlassPressGlowState()
    var dockBounds by remember { mutableStateOf<Rect?>(null) }
    var dockGlobalPoint by remember { mutableStateOf<Offset?>(null) }

    CompositionLocalProvider(LocalLiquidGlassStyle provides style) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DockGlassBar(
                contentColor = foreground,
                glowCenter = glowCenter,
                glowPressed = glowPressed,
                glowLongPressed = glowLongPressed,
                excludeSource = dockGlowToken,
                modifier = Modifier
                    .width(232.dp)
                    .onGloballyPositioned { dockBounds = it.boundsInRoot() }
                    .observeDockSelection(
                        onSwitch = switchToState,
                        onTouch = { local ->
                            glowCenter = local
                            val root = dockBounds?.let {
                                Offset(it.left + local.x, it.top + local.y)
                            }
                            dockGlobalPoint = root
                            root?.let { glowCoordinator?.move(it) }
                        },
                        onPressedChanged = { pressed ->
                            glowPressed = pressed
                            if (pressed) {
                                dockGlobalPoint?.let {
                                    glowCoordinator?.begin(it, dockGlowToken)
                                }
                            } else {
                                glowCoordinator?.end(dockGlowToken)
                            }
                        },
                        onLongPressChanged = { pressed ->
                            glowLongPressed = pressed
                            glowCoordinator?.updateLongPressed(pressed)
                        },
                        onPreviewChanged = { previewDestination = it },
                        onHaptic = onPressHaptic,
                    ),
            ) {
                DockTabButton(
                    label = "主页",
                    selected = visuallySelectedDestination == AppleDockDestination.HOME,
                    outlineIcon = R.drawable.ic_msg_home,
                    filledIcon = R.drawable.ic_msg_home_filled,
                    onClick = onHome,
                    modifier = Modifier.weight(1f),
                )
                DockTabButton(
                    label = "终端",
                    selected = visuallySelectedDestination == AppleDockDestination.TERMINAL,
                    outlineIcon = R.drawable.ic_msg_terminal,
                    filledIcon = R.drawable.ic_msg_terminal_filled,
                    onClick = onTerminal,
                    modifier = Modifier.weight(1f),
                )
                DockTabButton(
                    label = "设置",
                    selected = visuallySelectedDestination == AppleDockDestination.SETTINGS,
                    outlineIcon = R.drawable.ic_msg_settings,
                    filledIcon = R.drawable.ic_msg_settings_filled,
                    onClick = onSettings,
                    modifier = Modifier.weight(1f),
                )
            }

            Box(
                modifier = Modifier
                    .size(64.dp)
                    .observeGlassPressGlow(openDesktopGlowState),
            ) {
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
                        if (it) onPressHaptic()
                    },
                ) { tint -> DisplayGlyph(tint) }
                GlassNeighborGlow(
                    shape = CircleShape,
                    excludeSource = openDesktopGlowState.sourceToken,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

@Composable
private fun DockGlassBar(
    contentColor: Color,
    glowCenter: Offset?,
    glowPressed: Boolean,
    glowLongPressed: Boolean,
    excludeSource: Any?,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val backdrop = LocalLiquidGlassBackdrop.current
    val shape = remember { RoundedCornerShape(50) }
    val shellModifier = Modifier
        .shadow(
            elevation = 10.dp,
            shape = shape,
            clip = false,
            ambientColor = Color(0x14000000),
            spotColor = Color(0x24000000),
        )
        .then(
            if (backdrop != null) {
                Modifier.drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        lens(24.dp.toPx(), 24.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(width = 1.dp, alpha = 0.90f) },
                    shadow = { Shadow(alpha = 0f) },
                    innerShadow = { InnerShadow(radius = 0.dp, alpha = 0f) },
                )
            } else {
                Modifier.background(Color.White.copy(alpha = 0.82f), shape)
            },
        )
        .dockGlassRim(shape = shape, contentColor = contentColor, alpha = 0.85f)
    val glowAlpha by animateFloatAsState(
        targetValue = if (glowPressed) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "dock_glow_alpha",
    )
    val glowExpansion by animateFloatAsState(
        targetValue = if (glowLongPressed) 1f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "dock_glow_expansion",
    )

    Box(
        modifier = modifier
            .height(64.dp)
            .then(shellModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape),
            contentAlignment = Alignment.Center,
        ) {
            DockGlow(
                center = glowCenter,
                alpha = glowAlpha,
                expansion = glowExpansion,
                modifier = Modifier.fillMaxSize(),
            )
            GlassNeighborGlow(
                shape = shape,
                excludeSource = excludeSource,
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

@Composable
private fun DockTabButton(
    label: String,
    selected: Boolean,
    outlineIcon: Int,
    filledIcon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .semantics {
                contentDescription = label
                role = Role.Tab
                this.selected = selected
                onClick(label = label) {
                    onClick()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(64.dp),
            contentAlignment = Alignment.Center,
        ) {
            DockTabGlyph(
                selected = selected,
                outlineIcon = outlineIcon,
                filledIcon = filledIcon,
                tint = LocalLiquidGlassStyle.current.contentColor,
            )
        }
    }
}

@Composable
private fun DockTabGlyph(
    selected: Boolean,
    outlineIcon: Int,
    filledIcon: Int,
    tint: Color,
) {
    val fillProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        // 图标辨识动画：约 0.56 秒的实心/空心交叉过渡，比原来的弹簧明显慢，
        // 让拖动切换经过每个页签时都能看清轮廓图标变成实心图标。
        animationSpec = tween(
            durationMillis = 560,
            easing = FastOutSlowInEasing,
        ),
        label = "dock_tab_fill",
    )
    val fill = fillProgress.coerceIn(0f, 1f)
    val recognitionBump = sin(fill * PI.toFloat()).coerceAtLeast(0f)

    Box(
        modifier = Modifier
            .size(23.dp)
            .graphicsLayer {
                val scale = 1f + recognitionBump * 0.10f
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        if (fill < 0.999f) {
            Icon(
                painter = painterResource(outlineIcon),
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(1f - fill),
            )
        }
        if (fill > 0.001f) {
            Icon(
                painter = painterResource(filledIcon),
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(fill),
            )
        }
    }
}

@Composable
private fun DockGlow(
    center: Offset?,
    alpha: Float,
    expansion: Float,
    modifier: Modifier = Modifier,
) {
    if (center == null || alpha <= 0.001f) return
    Canvas(modifier = modifier) {
        val c = Offset(
            x = center.x.coerceIn(0f, size.width),
            y = center.y.coerceIn(0f, size.height),
        )
        val coreRadius = size.height * (0.58f + 0.34f * expansion)
        val haloRadius = size.height * (1.15f + 0.95f * expansion)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.17f * alpha),
                    Color.White.copy(alpha = 0.065f * alpha),
                    Color.Transparent,
                ),
                center = c,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = c,
            blendMode = BlendMode.Plus,
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.30f * alpha),
                    Color.White.copy(alpha = 0.10f * alpha),
                    Color.Transparent,
                ),
                center = c,
                radius = coreRadius,
            ),
            radius = coreRadius,
            center = c,
            blendMode = BlendMode.Plus,
        )
    }
}

private fun Modifier.observeDockSelection(
    onSwitch: State<(AppleDockDestination) -> Unit>,
    onTouch: (Offset) -> Unit,
    onPressedChanged: (Boolean) -> Unit,
    onLongPressChanged: (Boolean) -> Unit,
    onPreviewChanged: (AppleDockDestination?) -> Unit,
    onHaptic: () -> Unit,
): Modifier = pointerInput(Unit) {
    val hitWidth = size.width.toFloat().coerceAtLeast(1f)
    val hitHeight = size.height.toFloat().coerceAtLeast(1f)
    fun clamp(position: Offset): Offset = Offset(
        x = position.x.coerceIn(0f, hitWidth),
        y = position.y.coerceIn(0f, hitHeight),
    )
    fun indexAt(position: Offset): Int =
        ((position.x / hitWidth) * 3f).toInt().coerceIn(0, 2)
    fun destinationAt(index: Int): AppleDockDestination = when (index) {
        0 -> AppleDockDestination.HOME
        1 -> AppleDockDestination.TERMINAL
        else -> AppleDockDestination.SETTINGS
    }

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = clamp(down.position)
        var activeIndex = indexAt(start)
        onTouch(start)
        onPressedChanged(true)
        onLongPressChanged(false)
        onPreviewChanged(null)
        onHaptic()

        var released = false
        var cancelled = false
        val longPressTimedOut = withTimeoutOrNull<Boolean>(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    cancelled = true
                    return@withTimeoutOrNull false
                }
                val position = clamp(change.position)
                onTouch(position)
                activeIndex = indexAt(position)
                if (!change.pressed) {
                    released = true
                    return@withTimeoutOrNull false
                }
            }
            false
        } == null

        if (longPressTimedOut) {
            onLongPressChanged(true)
            onHaptic()
            // 长按后拖动只预览最近页签，真正的页面切换必须等松手。
            onPreviewChanged(destinationAt(activeIndex))

            var stillPressed = true
            var releasedAfterLongPress = false
            while (stillPressed) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    stillPressed = false
                } else {
                    val position = clamp(change.position)
                    onTouch(position)
                    val nextIndex = indexAt(position)
                    if (nextIndex != activeIndex) {
                        activeIndex = nextIndex
                        onHaptic()
                        onPreviewChanged(destinationAt(activeIndex))
                    }
                    if (!change.pressed) {
                        releasedAfterLongPress = true
                        stillPressed = false
                    }
                }
            }
            if (releasedAfterLongPress) {
                onSwitch.value(destinationAt(activeIndex))
            }
        } else if (released && !cancelled) {
            // 普通点击仍然保持“松手后切换”，不会一碰到底栏就误触发。
            onSwitch.value(destinationAt(activeIndex))
        }
        onPreviewChanged(null)
        onPressedChanged(false)
        onLongPressChanged(false)
    }
}

private fun Modifier.dockGlassRim(
    shape: Shape,
    contentColor: Color,
    alpha: Float,
): Modifier = drawWithContent {
    drawContent()
    val stroke = 1.dp.toPx()
    val inset = stroke / 2f
    val width = (size.width - stroke).coerceAtLeast(0f)
    val height = (size.height - stroke).coerceAtLeast(0f)
    if (width <= 0f || height <= 0f) return@drawWithContent

    val brush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = 0.92f * alpha),
        0.10f to Color.White.copy(alpha = 0.16f * alpha),
        0.55f to contentColor.copy(alpha = 0.025f * alpha),
        1.00f to contentColor.copy(alpha = 0.14f * alpha),
    )
    val outline = shape.createOutline(Size(width, height), layoutDirection, this)
    val style = Stroke(stroke)
    translate(inset, inset) {
        when (outline) {
            is Outline.Rounded -> drawRoundRect(
                brush = brush,
                topLeft = Offset(outline.roundRect.left, outline.roundRect.top),
                size = Size(outline.roundRect.width, outline.roundRect.height),
                cornerRadius = outline.roundRect.topLeftCornerRadius,
                style = style,
            )

            is Outline.Rectangle -> drawRect(
                brush = brush,
                topLeft = Offset(outline.rect.left, outline.rect.top),
                size = Size(outline.rect.width, outline.rect.height),
                style = style,
            )

            is Outline.Generic -> drawPath(path = outline.path, brush = brush, style = style)
        }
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
