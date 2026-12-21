package com.java.myapplication

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur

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
    internal var probeToken: Any? = null

    fun reset() {
        probeToken = null
        contentTopPx = Float.POSITIVE_INFINITY
    }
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
                state.contentTopPx = coordinates.boundsInRoot().top
            },
    )
}

internal object LinuxHubPageHeaderMetrics {
    /** 标题栏内容高度（不含状态栏）。 */
    val height = 72.dp

    /** 顶部模糊带在标题下缘继续延伸的过渡高度。 */
    val blurTail = 24.dp

    /** 标题栏和第一张卡片之间的固定呼吸位。 */
    val contentGap = 10.dp
}

/** 页面内容顶部应让出的真实高度（状态栏 + 标题栏 + 固定留白）。 */
@Composable
internal fun linuxHubPageContentTopPadding(): androidx.compose.ui.unit.Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
        LinuxHubPageHeaderMetrics.height +
        LinuxHubPageHeaderMetrics.contentGap

@Composable
internal fun LinuxHubPageHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val horizontal = if (onBack == null) 24.dp else 20.dp
    Row(
        modifier = modifier.fillMaxWidth().height(LinuxHubPageHeaderMetrics.height)
            .padding(horizontal = horizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Start,
    ) {
        if (onBack != null) {
            LinuxHubBackButton(onClick = onBack)
            Spacer(Modifier.width(12.dp))
        }
        Text(
            text = title,
            modifier = if (trailing != null) Modifier.weight(1f) else Modifier,
            color = AppleInk,
            fontSize = if (onBack == null) 29.sp else 27.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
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
    val backdrop = LocalGlassBackdrop.current
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val titleCoverage = statusBarHeight + LinuxHubPageHeaderMetrics.height
    val blurHeight = titleCoverage + LinuxHubPageHeaderMetrics.blurTail
    val density = LocalDensity.current
    val overlapState = scrollOverlapState ?: LocalLinuxHubScrollOverlap.current
    val headerBottomPx = with(density) { titleCoverage.toPx() }
    val overlapRangePx = with(density) { 18.dp.toPx() }.coerceAtLeast(1f)
    val contentTopPx = overlapState?.contentTopPx ?: Float.POSITIVE_INFINITY
    // 只看内容真实顶部位置：内容真正压进标题下缘后才开始出现，
    // 进入标题区 18dp 时达到满强度；页面在顶部或空页面时严格为 0。
    val contentActive = if (contentTopPx.isFinite()) {
        ((headerBottomPx - contentTopPx) / overlapRangePx).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(blurHeight),
    ) {
        if (contentActive > 0.001f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .topFadeBlur(
                        backdrop = backdrop,
                        contentActive = contentActive,
                    ),
            )
        }
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            LinuxHubPageHeader(title = title, onBack = onBack, trailing = trailing)
            Spacer(Modifier.height(LinuxHubPageHeaderMetrics.blurTail))
        }
    }
}

/**
 * 顶部吸顶区的纯模糊带。
 *
 * 模糊层本身用连续 alpha 遮罩渐隐，而不是画一个硬边矩形再往上盖黑色：
 * 顶部最深，标题覆盖区保持，最后在尾巴处连续消失到完全透明。
 */
@Composable
private fun Modifier.topFadeBlur(
    backdrop: Backdrop?,
    contentActive: Float,
    blurRadius: Dp = 64.dp,
): Modifier {
    if (backdrop == null) return this
    val density = LocalDensity.current
    val blurPx = with(density) { blurRadius.toPx() }
    val active = contentActive.coerceIn(0f, 1f)
    // 整块顶部黑模糊从 100 到 0 的均匀连续衰减。
    val fadeStops = arrayOf(
        0f to Color.Black.copy(alpha = 1f),
        1f to Color.Black.copy(alpha = 0f),
    )
    val blackAlpha = 0.34f * active
    val blackStops = arrayOf(
        0f to Color.Black.copy(alpha = blackAlpha),
        1f to Color.Black.copy(alpha = 0f),
    )
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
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
        }
        .drawBackdrop(
            backdrop = backdrop,
            shape = { androidx.compose.ui.graphics.RectangleShape },
            effects = { if (active > 0.01f) blur(blurPx * active) },
            highlight = null,
            shadow = null,
            onDrawBackdrop = { drawBackdrop ->
                drawBackdrop()
                if (active > 0.01f) {
                    // 黑色与模糊共用同一段连续线性衰减。
                    drawRect(
                        brush = Brush.verticalGradient(
                            colorStops = blackStops,
                            startY = 0f,
                            endY = size.height.coerceAtLeast(1f),
                        ),
                    )
                }
            },
        )
}

@Composable
internal fun LinuxHubBackButton(onClick: () -> Unit) {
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
