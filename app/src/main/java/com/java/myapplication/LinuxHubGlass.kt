package com.java.myapplication

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.kyant.shapes.RoundedCornerStyle
import com.kyant.shapes.RoundedRectangle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.sqrt

/**
 * 全应用唯一一处液态玻璃参数。
 *
 * 之前每个页面各写一套 `strength / rimAlpha / elevation`（0.54～0.70、0.50～0.82、4～8dp，
 * 一共十来个版本），同样的材质在不同页面手感完全不同。现在只有这里定义：
 * 任何地方要玻璃，就 `GlassPane { }`，不要再直接调 LiquidGlassSurface。
 */
/** Apple 连续曲率 R 圆角：所有玻璃卡片统一走这个构造。 */
internal fun continuousRoundedShape(radius: Dp): Shape =
    RoundedRectangle(radius, RoundedCornerStyle.Continuous)

internal fun continuousRoundedShape(radius: Float): Shape =
    RoundedRectangle(radius.dp, RoundedCornerStyle.Continuous)

internal object GlassStyle {
    /** 折射强度基准。0.55 = 上游 24dp / 48dp 原值。 */
    const val strength = 0.55f

    /** 不再使用；保留参数位，实际高光由 Highlight 决定。 */
    const val rimAlpha = 0.55f

    /** 上游 shadow = null，不投影。 */
    val elevation = 0.dp

    /** 普通玻璃本体零模糊。 */
    val blurRadius = 0.dp

    /** 顶部吸顶标题栏的真实模糊档位。 */
    val topBarBlurRadius = 24.dp

    /** 支持打赏 / 文件传输二级、三级弹层的独立模糊档位（90）。 */
    val elevatedBlurRadius = 90.dp

    /** 旧调用兼容位；新材质不再绘制霜面渐变。 */
    const val veil = 1f

    /**
     * 上游玻璃面：浅色背景是 5% 黑；壁纸偏暗时加深到 14%，让卡片和文字有稳定对比度。
     * 采样层仍然直接透出背景，不能变成一块不透明底。
     */
    val surfaceTint: Color
        get() = Color.Black.copy(alpha = if (AppPalette.darkBackdrop) 0.14f else 0.05f)

    /** 常规卡片圆角。 */
    val cardShape: Shape = continuousRoundedShape(26.dp)

    /** 玻璃按压时统一使用的缩放（原 LiquidGlassIconButton 的 Snappy 手感）。 */
    const val pressScale = 0.94f

    /** 长按时的二次反馈。 */
    const val longPressScale = 0.90f

    /** 弹层（在选择项之上再悬浮一层，用同一个材质，不另立一套）。 */
    val scrim = Color(0x1F000000)
}

/**
 * App-wide press light shared by every glass surface. Coordinates are kept in
 * root space so adjacent panels can paint the same expanding light at the
 * point where the finger actually went down.
 */
internal val LocalGlassGlowCoordinator =
    compositionLocalOf<GlassGlowCoordinator?> { null }

/**
 * True inside a pressable that already moves the whole glass container.
 * Nested glass must not translate again, otherwise only its contents move and
 * the surface looks like it is being "pulled by the text".
 */
internal val LocalGlassFollowHost = compositionLocalOf { false }

internal class GlassGlowCoordinator {
    var pressRoot by mutableStateOf<Offset?>(null)
    var pressed by mutableStateOf(false)
    var longPressed by mutableStateOf(false)
    var sourceToken by mutableStateOf<Any?>(null)

    fun begin(root: Offset, source: Any) {
        pressRoot = root
        pressed = true
        longPressed = false
        sourceToken = source
    }

    fun move(root: Offset) {
        if (pressed) pressRoot = root
    }

    fun updateLongPressed(value: Boolean) {
        if (pressed) longPressed = value
    }

    fun end(source: Any) {
        if (sourceToken === source) {
            pressed = false
            longPressed = false
        }
    }
}

internal class GlassPressGlowState(
    val coordinator: GlassGlowCoordinator? = null,
) {
    /** One identity per glass node, so nested glass does not end another finger's glow. */
    val sourceToken: Any = Any()
    var center by mutableStateOf<Offset?>(null)
    var pressed by mutableStateOf(false)
    var longPressed by mutableStateOf(false)
    var rootBounds by mutableStateOf<Rect?>(null)

    /** 手指按下后相对按点的位移，单位 px；玻璃本体按这个值跟手偏移。 */
    var dragOffset by mutableStateOf(Offset.Zero)
    var pressStart by mutableStateOf<Offset?>(null)

    fun toRoot(local: Offset): Offset {
        val bounds = rootBounds ?: return local
        return Offset(bounds.left + local.x, bounds.top + local.y)
    }
}

@Composable
internal fun rememberGlassPressGlowState(): GlassPressGlowState {
    val coordinator = LocalGlassGlowCoordinator.current
    return remember(coordinator) { GlassPressGlowState(coordinator) }
}

/**
 * 全应用玻璃共用的按压光晕。
 *
 * 只观察指针，不消费事件，所以不会抢掉玻璃里原有的 clickable、长按、拖动或滚动。
 * 短按立即亮起并淡出；按住超过系统长按阈值后扩散增强；移动时中心跟手。
 */
internal fun Modifier.observeGlassPressGlow(state: GlassPressGlowState): Modifier =
    onGloballyPositioned { state.rootBounds = it.boundsInRoot() }
        .pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            state.center = down.position
            state.pressStart = down.position
            state.dragOffset = Offset.Zero
            state.pressed = true
            state.longPressed = false
            state.coordinator?.begin(state.toRoot(down.position), state.sourceToken)
            try {
                val longPressed = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) return@withTimeoutOrNull false
                        state.center = change.position
                        state.dragOffset = glassFollowOffset(change.position - (state.pressStart ?: down.position))
                        state.coordinator?.move(state.toRoot(change.position))
                        if (!change.pressed) return@withTimeoutOrNull false
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                } == null

                if (longPressed) {
                    state.longPressed = true
                    state.coordinator?.updateLongPressed(true)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) break
                        state.center = change.position
                        state.dragOffset = glassFollowOffset(change.position - (state.pressStart ?: down.position))
                        state.coordinator?.move(state.toRoot(change.position))
                        if (!change.pressed) break
                    }
                }
            } finally {
                state.pressed = false
                state.longPressed = false
                state.dragOffset = Offset.Zero
                state.pressStart = null
                state.coordinator?.end(state.sourceToken)
            }
        }
    }

/**
 * 玻璃跟手位移：越拖越跟，但最多偏出自身尺寸的一小段，避免整块从手指下飞走。
 * 位移在按压期间直接跟手，抬手后由 animateOffsetAsState 弹簧回零。
 */
internal fun glassFollowOffset(delta: Offset): Offset {
    // 玻璃不是整块平移：拉长形变由 graphicsLayer 负责，这里只保留很小的位移。
    val maxX = 6f
    val maxY = 5f
    val rawX = delta.x * 0.07f
    val rawY = delta.y * 0.07f
    return Offset(
        rawX.coerceIn(-maxX, maxX),
        rawY.coerceIn(-maxY, maxY),
    )
}

/** 玻璃拉伸系数：往哪边拉就往哪边变长，同时整体略微压扁。 */
internal data class GlassPullDeformation(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0.5f,
)

internal fun glassPullDeformation(delta: Offset, boundsWidth: Float, boundsHeight: Float): GlassPullDeformation {
    if (boundsWidth <= 0f || boundsHeight <= 0f) return GlassPullDeformation()
    val nx = (delta.x / boundsWidth).coerceIn(-1f, 1f)
    val ny = (delta.y / boundsHeight).coerceIn(-1f, 1f)
    val pull = kotlin.math.hypot(nx.toDouble(), ny.toDouble()).toFloat().coerceIn(0f, 1f)
    if (pull <= 0.001f) return GlassPullDeformation()
    // 沿拉动方向拉长，垂直方向略压扁；支点放到被拉的一侧，看起来是“被拉长”而不是整体挪动。
    val alongX = kotlin.math.abs(nx) >= kotlin.math.abs(ny)
    val stretch = 1f + 0.10f * pull
    val flatten = 1f - 0.06f * pull
    return if (alongX) {
        GlassPullDeformation(
            scaleX = stretch,
            scaleY = flatten,
            pivotX = if (nx >= 0f) 1f else 0f,
            pivotY = 0.5f,
        )
    } else {
        GlassPullDeformation(
            scaleX = flatten,
            scaleY = stretch,
            pivotX = 0.5f,
            pivotY = if (ny >= 0f) 1f else 0f,
        )
    }
}

private fun smoothstep(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun distanceToBounds(point: Offset, bounds: Rect): Float {
    val dx = maxOf(bounds.left - point.x, 0f, point.x - bounds.right)
    val dy = maxOf(bounds.top - point.y, 0f, point.y - bounds.bottom)
    return sqrt(dx * dx + dy * dy)
}

private fun DrawScope.drawGlassGlow(
    center: Offset,
    haloRadius: Float,
    coreRadius: Float,
    alpha: Float,
    influence: Float,
) {
    val visibleAlpha = alpha * influence
    if (visibleAlpha <= 0.001f || haloRadius <= 0.01f) return
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.17f * visibleAlpha),
                Color.White.copy(alpha = 0.065f * visibleAlpha),
                Color.Transparent,
            ),
            center = center,
            radius = haloRadius,
        ),
        radius = haloRadius,
        center = center,
        blendMode = BlendMode.Plus,
    )
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.30f * visibleAlpha),
                Color.White.copy(alpha = 0.10f * visibleAlpha),
                Color.Transparent,
            ),
            center = center,
            radius = coreRadius,
        ),
        radius = coreRadius,
        center = center,
        blendMode = BlendMode.Plus,
    )
}

@Composable
internal fun GlassPressGlow(
    state: GlassPressGlowState,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    val coordinator = state.coordinator
    val sharedPressRoot = coordinator?.pressRoot
    val useShared = coordinator != null && sharedPressRoot != null
    val active = if (useShared) coordinator!!.pressed else state.pressed
    val longPressed = if (useShared) coordinator!!.longPressed else state.longPressed

    val alpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (active) 70 else 340,
            easing = FastOutSlowInEasing,
        ),
        label = "glass_press_glow_alpha",
    )
    val expansion by animateFloatAsState(
        targetValue = when {
            longPressed -> 1.35f
            active -> 0.18f
            else -> 0.55f
        },
        animationSpec = tween(
            durationMillis = if (longPressed) 520 else 360,
            easing = FastOutSlowInEasing,
        ),
        label = "glass_press_glow_expansion",
    )
    val localCenter = if (useShared) {
        val bounds = state.rootBounds ?: return
        Offset(sharedPressRoot.x - bounds.left, sharedPressRoot.y - bounds.top)
    } else {
        state.center ?: return
    }
    val density = LocalDensity.current

    Canvas(modifier = modifier.clip(shape)) {
        if (alpha <= 0.001f) return@Canvas
        if (useShared && sharedPressRoot != null) {
            val bounds = state.rootBounds ?: return@Canvas
            val haloRadius = with(density) { (120.dp + 150.dp * expansion).toPx() }
            val distance = distanceToBounds(sharedPressRoot, bounds)
            val influence = smoothstep(1f - distance / haloRadius)
            if (influence <= 0.001f) return@Canvas
            drawGlassGlow(
                center = localCenter,
                haloRadius = haloRadius,
                coreRadius = haloRadius * 0.46f,
                alpha = alpha,
                influence = influence,
            )
        } else {
            val c = Offset(
                x = localCenter.x.coerceIn(0f, size.width),
                y = localCenter.y.coerceIn(0f, size.height),
            )
            val reach = maxOf(size.width, size.height)
            val haloRadius = (reach * (0.46f + 0.25f * expansion)).coerceAtLeast(1f)
            drawGlassGlow(
                center = c,
                haloRadius = haloRadius,
                coreRadius = haloRadius * 0.46f,
                alpha = alpha,
                influence = 1f,
            )
        }
    }
}

/**
 * Light painted by a neighbouring glass node (dock, standalone round button).
 * The source node keeps its own built-in press effect; this layer only mirrors
 * light coming from other glass nodes in the same scene.
 */
@Composable
internal fun GlassNeighborGlow(
    shape: Shape,
    excludeSource: Any? = null,
    modifier: Modifier = Modifier,
) {
    val coordinator = LocalGlassGlowCoordinator.current ?: return
    val pressRoot = coordinator.pressRoot ?: return
    if (excludeSource != null && coordinator.sourceToken === excludeSource) return

    val alpha by animateFloatAsState(
        targetValue = if (coordinator.pressed) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (coordinator.pressed) 70 else 340,
            easing = FastOutSlowInEasing,
        ),
        label = "glass_neighbor_glow_alpha",
    )
    val expansion by animateFloatAsState(
        targetValue = when {
            coordinator.longPressed -> 1.35f
            coordinator.pressed -> 0.18f
            else -> 0.55f
        },
        animationSpec = tween(
            durationMillis = if (coordinator.longPressed) 520 else 360,
            easing = FastOutSlowInEasing,
        ),
        label = "glass_neighbor_glow_expansion",
    )
    var rootBounds by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current

    Canvas(
        modifier = modifier
            .onGloballyPositioned { rootBounds = it.boundsInRoot() }
            .clip(shape),
    ) {
        if (alpha <= 0.001f) return@Canvas
        val bounds = rootBounds ?: return@Canvas
        val haloRadius = with(density) { (120.dp + 150.dp * expansion).toPx() }
        val distance = distanceToBounds(pressRoot, bounds)
        val influence = smoothstep(1f - distance / haloRadius)
        if (influence <= 0.001f) return@Canvas
        drawGlassGlow(
            center = Offset(pressRoot.x - bounds.left, pressRoot.y - bounds.top),
            haloRadius = haloRadius,
            coreRadius = haloRadius * 0.46f,
            alpha = alpha,
            influence = influence,
        )
    }
}

@Composable
internal fun GlassPane(
    modifier: Modifier = Modifier,
    shape: Shape = GlassStyle.cardShape,
    strength: Float = GlassStyle.strength,
    surfaceTint: Color = GlassStyle.surfaceTint,
    /**
     * 0.dp = 不投影。
     *
     * Compose 的 `shadow(clip = false)` 阴影会从**透明表面内部**透出来，实测把按钮内部
     * 压暗约 4/255（255 → 251），在纯白背景上看起来就是"按钮自带一层灰底"。
     * 液态玻璃不该有底色，所以玻璃按钮一律 elevation = 0。
     */
    elevation: Dp = GlassStyle.elevation,
    blurRadius: Dp = GlassStyle.blurRadius,
    backdrop: com.kyant.backdrop.Backdrop? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (isMaterial3Ui) {
        val clickModifier = if (onClick != null) {
            Modifier
                .semantics {
                    role = Role.Button
                    onClick(label = null) { onClick(); true }
                    if (onLongClick != null) onLongClick(label = null) { onLongClick(); true }
                }
                .clickable(role = Role.Button, onClick = onClick)
        } else {
            Modifier
        }
        Surface(
            modifier = modifier.then(clickModifier),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 1.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                content()
            }
        }
        return
    }
    val glowState = rememberGlassPressGlowState()
    val press = rememberGlassPressAnimation(glowState)
    val interaction = remember { MutableInteractionSource() }
    val clickModifier = if (onClick != null) {
        Modifier
            .semantics {
                role = Role.Button
                onClick(label = null) { onClick(); true }
                if (onLongClick != null) onLongClick(label = null) { onLongClick(); true }
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }
    val followsHost = LocalGlassFollowHost.current
    val follow by animateOffsetAsState(
        targetValue = if (followsHost) Offset.Zero else glowState.dragOffset,
        animationSpec = tween(
            durationMillis = if (glowState.pressed) 34 else 260,
            easing = FastOutSlowInEasing,
        ),
        label = "glass_follow_offset",
    )
    Box(
        modifier = modifier
            .observeGlassPressGlow(glowState)
            .then(clickModifier)
            .graphicsLayer {
                val scale = press.scale
                scaleX = scale
                scaleY = scale
                translationX = follow.x
                translationY = follow.y
            }
            .glassPanel(
                shape = shape,
                strength = strength,
                surfaceColor = surfaceTint,
                elevation = elevation,
                rimAlpha = GlassStyle.rimAlpha,
                veil = GlassStyle.veil,
                blurRadius = blurRadius,
                backdrop = backdrop ?: LocalGlassBackdrop.current,
            ),
        contentAlignment = Alignment.Center,
    ) {
        GlassPressGlow(
            state = glowState,
            shape = shape,
            modifier = Modifier.matchParentSize(),
        )
        content()
    }
}

@Composable
private fun rememberGlassPressAnimation(state: GlassPressGlowState): GlassPressAnimation {
    val haptic = LocalHapticFeedback.current
    val longPressed = state.longPressed
    val pressed = state.pressed
    val scale by animateFloatAsState(
        targetValue = when {
            longPressed -> GlassStyle.longPressScale
            pressed -> GlassStyle.pressScale
            else -> 1f
        },
        animationSpec = lotusSpring(if (pressed) LotusSpringPreset.Snappy else LotusSpringPreset.Smooth),
        label = "glass_press_scale",
    )
    LaunchedEffect(longPressed) {
        if (longPressed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    return remember(scale) { GlassPressAnimation(scale) }
}

private data class GlassPressAnimation(val scale: Float)

/**
 * 玻璃弹层。
 *
 * 关键：**必须画在 LiquidGlassScene 的 overlay 层里**。
 *
 * 这个库的玻璃不是"实时模糊背后的像素"，而是拿 `LiquidGlassScene` 录下来的图层当底片：
 * - page 层的玻璃，底片只有 background（那张白渐变）→ 所以放在 page 里的弹窗永远是白卡，
 *   而且会把底下的列表整块盖住。之前就是这样。
 * - overlay 层的玻璃，底片是 background + page 合成 → 才是真的"透出下面的内容"。
 *
 * 所以这里不直接就地渲染，而是把卡片注册到 [ModalHost]，由 MainActivity 的
 * overlay 层统一画出来。`Dialog` / `Popup` 也不行——独立窗口采不到底片。
 */
internal class ModalEntry(val render: @Composable () -> Unit)

internal object ModalHost {
    val stack = mutableStateListOf<ModalEntry>()
}

@Composable
internal fun GlassDialog(
    onDismiss: () -> Unit,
    strength: Float = GlassStyle.strength,
    blurRadius: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (isMaterial3Ui) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = 26.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 380.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                        content = content,
                    )
                }
            }
        }
        return
    }
    val dismissState = rememberUpdatedState(onDismiss)
    val strengthState = rememberUpdatedState(strength)
    val blurState = rememberUpdatedState(blurRadius)
    val contentState = rememberUpdatedState(content)
    DisposableEffect(Unit) {
        val entry = ModalEntry {
            GlassDialogBody(
                onDismiss = { dismissState.value() },
                strength = strengthState.value,
                blurRadius = blurState.value,
            ) {
                contentState.value.invoke(this)
            }
        }
        ModalHost.stack.add(entry)
        onDispose { ModalHost.stack.remove(entry) }
    }
}

@Composable
internal fun GlassDialogHost() {
    if (!isMaterial3Ui) ModalHost.stack.lastOrNull()?.render()
}

@Composable
private fun GlassDialogBody(
    onDismiss: () -> Unit,
    strength: Float,
    blurRadius: Dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val noRipple = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GlassStyle.scrim)
            .clickable(interactionSource = noRipple, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 26.dp)
                .widthIn(max = 380.dp)
                .clickable(interactionSource = noRipple, indication = null) {},
        ) {
            GlassPane(
                modifier = Modifier.fillMaxWidth(),
                strength = strength,
                blurRadius = blurRadius,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * 浮空控件槽位 —— 和弹层同一个道理，必须画在 overlay 层。
 *
 * page 层的玻璃采样的是 background 那层的底片，页内自己的卡片它看不见，
 * 所以放在 page 里的按钮永远是一张"白卡"（用户原话：不透、下面还有一层底）。
 * 注册到 overlay 之后，底片是 background + page 的合成，按钮才真的透出下面的内容。
 */
internal class FloatingEntry(val render: @Composable () -> Unit)

internal object FloatingHost {
    val stack = mutableStateListOf<FloatingEntry>()
}

@Composable
internal fun FloatingHostRender() {
    if (!isMaterial3Ui) FloatingHost.stack.lastOrNull()?.render()
}

@Composable
internal fun FloatingSlot(content: @Composable () -> Unit) {
    if (isMaterial3Ui) {
        content()
        return
    }
    val state = rememberUpdatedState(content)
    DisposableEffect(Unit) {
        val entry = FloatingEntry { state.value() }
        FloatingHost.stack.add(entry)
        onDispose { FloatingHost.stack.remove(entry) }
    }
}
