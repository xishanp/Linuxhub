package com.java.myapplication

import com.doro.terminal.shell.tr

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur

/**
 * 二级/三级页共用的半透明吸顶标题。
 *
 * 标题栏覆盖在滚动内容之上；页面自己负责在内容顶部让出
 * 真实状态栏高度 + 标题栏高度 + 固定留白，
 * 这样进入页面时卡片不会被标题栏盖住，滚动后才从标题下面经过。
 */
/**
 * 当前页面滚动内容的真实顶部位置（root 坐标，px）。
 * 由页面内容顶部的 [LinuxHubContentTopProbe] 写入，标题模糊只读这个坐标，
 * 不再根据手势方向或累计滑动量猜测。
 */
internal class LinuxHubScrollOverlapState {
    var contentTopPx by mutableFloatStateOf(Float.POSITIVE_INFINITY)
    /** LazyColumn 把顶部探针回收后，内容必然已经滚到标题下方。 */
    var isProbeOffscreen by mutableStateOf(false)
        private set
    private var hasProbe = false

    /**
     * 页面转场期间 AnimatedContent 可能先给新内容一个尚未 placement 的 root y=0；
     * 新页真正内容一定有顶部留白，所以首次采样为 0 时丢弃，等下一次 placement。
     */
    fun updateContentTop(topPx: Float) {
        if (!topPx.isFinite()) return
        if (!hasProbe && topPx <= 0f) return
        hasProbe = true
        isProbeOffscreen = false
        contentTopPx = topPx
    }

    fun markProbeOffscreen() {
        isProbeOffscreen = true
    }

    fun reset() {
        hasProbe = false
        isProbeOffscreen = false
        contentTopPx = Float.POSITIVE_INFINITY
    }
}

/**
 * 带顶部 [LinuxHubContentTopProbe] 的 LazyColumn 必须用这个 state。
 *
 * 探针在列表第一个 item 里，快速 fling 时 LaunchedEffect 还没把它移出标题区，
 * LazyColumn 就可能先把探针回收掉，导致 onGloballyPositioned 停在旧坐标、模糊永远不触发。
 * 这里直接观察 LazyListState：只要列表已经布局且第一个 item 不在可见区，就明确标记为离屏。
 */
@Composable
internal fun rememberLinuxHubLazyListState(): LazyListState {
    val listState = rememberLazyListState()
    val overlapState = LocalLinuxHubScrollOverlap.current
    LaunchedEffect(listState, overlapState) {
        if (overlapState == null) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val hasVisibleItems = info.totalItemsCount > 0 && info.visibleItemsInfo.isNotEmpty()
            hasVisibleItems && info.visibleItemsInfo.none { it.index == 0 }
        }.collect { probeOffscreen ->
            if (probeOffscreen) overlapState.markProbeOffscreen()
        }
    }
    return listState
}

internal val LocalLinuxHubScrollOverlap =
    staticCompositionLocalOf<LinuxHubScrollOverlapState?> { null }

@Composable
internal fun LinuxHubContentTopProbe(modifier: Modifier = Modifier) {
    val state = LocalLinuxHubScrollOverlap.current ?: return
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .onGloballyPositioned { coordinates ->
                if (!coordinates.isAttached ||
                    coordinates.size.width <= 0 ||
                    coordinates.size.height <= 0
                ) return@onGloballyPositioned
                state.updateContentTop(coordinates.boundsInRoot().top)
            },
    )
}

internal object LinuxHubPageHeaderMetrics {
    /** 标题栏内容高度（不含状态栏）。 */
    val height = 72.dp

    /** 顶部模糊带在标题下缘继续延伸的过渡高度。 */
    val blurTail = 18.dp

    /** 标题栏和第一张卡片之间的固定呼吸位。 */
    val contentGap = 10.dp
}

/** 页面内容顶部应让出的真实高度（状态栏 + 标题栏 + 固定留白）。 */
@Composable
internal fun linuxHubPageContentTopPadding(): androidx.compose.ui.unit.Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
        (if (isMaterial3Ui) 64.dp else LinuxHubPageHeaderMetrics.height) +
        LinuxHubPageHeaderMetrics.contentGap

@Composable
internal fun LinuxHubPageHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    collapseProgress: Float = 0f,
) {
    val horizontal = if (onBack == null) 24.dp else 20.dp
    val progress = collapseProgress.coerceIn(0f, 1f)
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(LinuxHubPageHeaderMetrics.height),
    ) {
        val headerWidthPx = with(density) { maxWidth.toPx() }
        val startX = with(density) {
            (horizontal + if (onBack != null) 56.dp else 0.dp).toPx()
        }
        var titleWidthPx by remember { mutableIntStateOf(0) }
        val centeredX = ((headerWidthPx - titleWidthPx) / 2f).coerceAtLeast(0f)
        val titleX = startX + (centeredX - startX) * progress
        val startFontSize = if (onBack == null) 29f else 27f
        val fontSize = startFontSize + (24f - startFontSize) * progress
        val letterSpacing = -0.4f + (-0.1f + 0.4f) * progress

        if (onBack != null) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = horizontal),
            ) {
                LinuxHubBackButton(onClick = onBack)
            }
        }
        if (trailing != null) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = horizontal),
            ) {
                trailing()
            }
        }
        Text(
            text = title,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .onSizeChanged { titleWidthPx = it.width }
                .graphicsLayer { translationX = titleX },
            color = AppleInk,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = letterSpacing.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 顶部吸顶标题：直接画在 AppleGlassScene 的 overlay 层。
 *
 * 这里不能只登记不绘制，否则页面标题会全部消失；也不能在页面里再画一份，
 * 否则会和 overlay 重复。全应用统一由这里画唯一一份标题和真实模糊玻璃层。
 */
@Composable
internal fun LinuxHubPageHeaderOverlay(
    title: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    scrollOverlapState: LinuxHubScrollOverlapState? = null,
) {
    if (isMaterial3Ui) {
        Material3PageTopBar(
            title = title,
            onBack = onBack,
            modifier = modifier,
            trailing = trailing,
        )
        return
    }
    val backdrop = LocalGlassBackdrop.current
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val titleCoverage = statusBarHeight + LinuxHubPageHeaderMetrics.height
    val blurHeight = titleCoverage + LinuxHubPageHeaderMetrics.blurTail
    val density = LocalDensity.current
    val overlapState = scrollOverlapState ?: LocalLinuxHubScrollOverlap.current
    val headerBottomPx = with(density) { titleCoverage.toPx() }
    val contentTopPx = overlapState?.contentTopPx ?: Float.POSITIVE_INFINITY
    // 探针被 LazyColumn 回收时，内容一定已经进入标题区；其余情况仍按真实坐标判断。
    // 强度交给时间插值：快速滑过标题下沿时也连续淡入/淡出，不会一帧从 0 跳到 100。
    val hasOverlap = overlapState?.isProbeOffscreen == true ||
        (contentTopPx.isFinite() && contentTopPx < headerBottomPx)
    val haptic = LocalHapticFeedback.current
    var lastHapticOverlap by remember(scrollOverlapState) { mutableStateOf(hasOverlap) }
    LaunchedEffect(hasOverlap) {
        if (hasOverlap != lastHapticOverlap) {
            lastHapticOverlap = hasOverlap
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    val blurActivation = remember(scrollOverlapState) { Animatable(0f) }
    LaunchedEffect(scrollOverlapState, hasOverlap) {
        blurActivation.animateTo(
            targetValue = if (hasOverlap) 1f else 0f,
            animationSpec = tween(
                durationMillis = 150,
                easing = FastOutSlowInEasing,
            ),
        )
    }
    val blurAlpha = blurActivation.value.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(blurHeight),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .topFadeBlur(
                    backdrop = backdrop,
                    active = blurAlpha,
                ),
        )
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            LinuxHubPageHeader(
                title = title,
                onBack = onBack,
                trailing = trailing,
                collapseProgress = blurAlpha,
            )
            Spacer(Modifier.height(LinuxHubPageHeaderMetrics.blurTail))
        }
    }
}

/**
 * 顶部吸顶区的渐进模糊带。
 *
 * 直接复用 KernelSU 同源的 Miuix progressive blur：
 * 顶部 20dp 最强，沿 Top 渐变曲线逐步降到 0；黑 scrim 的停靠点/透明度与
 * KernelSU 的 GlassTopAppBar 一致，只把颜色替换成黑色。
 */
@Composable
private fun Modifier.topFadeBlur(
    backdrop: Backdrop?,
    active: Float,
): Modifier {
    if (backdrop == null) return this
    // KernelSU 的 GlassTopAppBar 走 Miuix 0.9.5 的 progressiveTextureBlur。
    // 这里用同一套算法（0.9.4 的 progressive blur），API < 33 无 RuntimeShader 时退回原 Kyant 实现。
    val useMiuix = remember { isRuntimeShaderSupported() }
    return if (useMiuix) {
        miuixTopFadeBlur(backdrop = backdrop, active = active)
    } else {
        legacyTopFadeBlur(backdrop = backdrop, active = active)
    }
}

@Composable
private fun Modifier.miuixTopFadeBlur(
    backdrop: Backdrop,
    active: Float,
): Modifier {
    val miuixBackdrop = remember(backdrop) { MiuixBackdropAdapter(backdrop) }
    val layerAlpha = active.coerceIn(0f, 1f)
    val bandActive = layerAlpha > 0.001f
    // 停靠点/透明度照抄 KernelSU GlassTopAppBar，只把 surface 颜色换成黑色。
    val scrimBrush = remember {
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.56f),
            0.25f to Color.Black.copy(alpha = 0.48f),
            0.5f to Color.Black.copy(alpha = 0.34f),
            0.75f to Color.Black.copy(alpha = 0.16f),
            0.9f to Color.Black.copy(alpha = 0.05f),
            1f to Color.Transparent,
        )
    }
    return this
        .graphicsLayer { alpha = layerAlpha }
        .progressiveTextureBlur(
            backdrop = miuixBackdrop,
            shape = androidx.compose.ui.graphics.RectangleShape,
            blurRadius = 20f,
            gradient = ProgressiveBlur.Top,
            enabled = bandActive,
        )
        .drawWithContent {
            drawContent()
            if (bandActive) {
                drawRect(brush = scrimBrush)
            }
        }
}

/** Android 12 及以下的回退路径：保留改造前的 Kyant 模糊，避免低版本直接丢失顶栏模糊。 */
@Composable
private fun Modifier.legacyTopFadeBlur(
    backdrop: Backdrop,
    active: Float,
    blurRadius: Dp = 64.dp,
): Modifier {
    val density = LocalDensity.current
    val blurPx = with(density) { blurRadius.toPx() }
    val layerAlpha = active.coerceIn(0f, 1f)
    val fadeStops = arrayOf(
        0f to Color.Black.copy(alpha = 1f),
        1f to Color.Black.copy(alpha = 0f),
    )
    val blackStops = arrayOf(
        0f to Color.Black.copy(alpha = 0.34f),
        1f to Color.Black.copy(alpha = 0f),
    )
    return this
        .graphicsLayer {
            alpha = layerAlpha
            compositingStrategy = CompositingStrategy.Offscreen
        }
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = fadeStops,
                    startY = 0f,
                    endY = size.height.coerceAtLeast(1f),
                ),
                blendMode = BlendMode.DstIn,
            )
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = blackStops,
                    startY = 0f,
                    endY = size.height.coerceAtLeast(1f),
                ),
            )
        }
        .drawBackdrop(
            backdrop = backdrop,
            shape = { androidx.compose.ui.graphics.RectangleShape },
            effects = { blur(blurPx) },
            highlight = null,
            shadow = null,
            onDrawBackdrop = { drawBackdrop -> drawBackdrop() },
        )
}

/**
 * Miuix Backdrop 适配器：底层录制仍然沿用现有的 Kyant backdrop，
 * 只把采样交给 Miuix 的 progressive blur 管线，避免再录一份页面。
 */
private class MiuixBackdropAdapter(
    private val source: Backdrop,
) : top.yukonga.miuix.kmp.blur.Backdrop {
    override val isCoordinatesDependent: Boolean
        get() = source.isCoordinatesDependent

    override val offsetResidualX: Float get() = 0f
    override val offsetResidualY: Float get() = 0f

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Int,
    ) {
        if (downscaleFactor <= 1) {
            with(source) {
                drawBackdrop(
                    density = density,
                    coordinates = coordinates,
                    layerBlock = layerBlock,
                )
            }
            return
        }
        val inv = 1f / downscaleFactor
        withTransform({
            scale(inv, inv, pivot = Offset.Zero)
        }) {
            with(source) {
                drawBackdrop(
                    density = density,
                    coordinates = coordinates,
                    layerBlock = layerBlock,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Material3PageTopBar(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = painterResource(R.drawable.ic_keyboard_arrow_left),
                        contentDescription = tr(R.string.main_action_back),
                    )
                }
            }
        },
        actions = {
            if (trailing != null) {
                Box(Modifier.padding(end = 12.dp)) { trailing() }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
            navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
            actionIconContentColor = MaterialTheme.colorScheme.onBackground,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
internal fun LinuxHubBackButton(onClick: () -> Unit) {
    if (isMaterial3Ui) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_keyboard_arrow_left),
                contentDescription = tr(R.string.main_action_back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        return
    }
    LinuxHubPressable(
        onClick = onClick,
        modifier = Modifier.size(44.dp),
        pressedScale = 0.92f,
    ) {
        GlassPane(
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
        ) {
            // 表面内容是 BoxScope，Canvas 不居中的话箭头会贴在圆的左上角（看起来“歪了”）。
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(19.dp)) {
                    val stroke = 2.dp.toPx()
                    // ← 形态：横线 + 箭头头，比纯 chevron 视觉重心更稳（纯 chevron 看着会“歪”）。
                    drawLine(
                        color = AppleInk,
                        start = Offset(size.width * 0.24f, size.height * 0.50f),
                        end = Offset(size.width * 0.78f, size.height * 0.50f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = AppleInk,
                        start = Offset(size.width * 0.46f, size.height * 0.20f),
                        end = Offset(size.width * 0.24f, size.height * 0.50f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = AppleInk,
                        start = Offset(size.width * 0.24f, size.height * 0.50f),
                        end = Offset(size.width * 0.46f, size.height * 0.80f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}
