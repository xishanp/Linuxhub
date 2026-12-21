package com.java.myapplication

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.abs
import kotlin.math.sign

/** 真实背景层（壁纸/水印）的采样源；页面内按钮必须用它，避免采到页面内容或空白。 */
internal val LocalBackgroundGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * 屏幕坐标玻璃采样。
 *
 * 库自带的 [LayerBackdrop] 只按 `localPositionOf` 做平移采样：玻璃一旦处在带缩放/旋转的父层里
 * （例如 overscroll 回弹时的 `scaleY`），它采样到的背景就会被父层一起拉伸，看起来像“把旧壁纸
 * 焊在玻璃上”。
 *
 * 这里改成用 [LayoutCoordinates.transformFrom] 算出背景层到玻璃本地空间的完整变换矩阵，
 * 把父层形变反向抵消掉：玻璃外形可以跟着页面回弹一起被拉长，但里面的壁纸始终和屏幕上的
 * 真背景保持 1:1 对齐。
 */
@Stable
internal class ScreenSpaceBackdrop(
    private val source: LayerBackdrop,
) : Backdrop {

    /** 背景录制盒自己的坐标，由 [AppleGlassScene] 的 onGloballyPositioned 维护。 */
    var sourceCoordinates: LayoutCoordinates? = null

    override val isCoordinatesDependent: Boolean = true

    private val matrix = Matrix()

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val glass = coordinates ?: return
        val bg = sourceCoordinates ?: return
        if (!glass.isAttached || !bg.isAttached) return

        val composed = runCatching {
            glass.transformFrom(bg, matrix)
            true
        }.getOrDefault(false)

        if (composed) {
            withTransform({ transform(matrix) }) {
                drawLayer(source.graphicsLayer)
            }
            return
        }

        // 兜底：至少保持原来的平移采样，不至于整块玻璃消失。
        val offset = runCatching { bg.localPositionOf(glass) }.getOrNull() ?: return
        withTransform({ translate(-offset.x, -offset.y) }) {
            drawLayer(source.graphicsLayer)
        }
    }
}

/**
 * 与 Android 12 拉伸回弹视觉接近、但**不经过整页 RenderNode.stretch()** 的 overscroll。
 *
 * 为什么不直接用系统默认：
 * 系统默认的 [androidx.compose.foundation.StretchOverscrollNode] 在录制完页面之后才调用
 * RenderNode.stretch()，玻璃在录制时已经采样完背景，随后整块内容一起被平台拉伸，导致玻璃里的
 * 背景和外面真实背景错位（假玻璃）。
 *
 * 这里改为在 Compose 层用 graphicsLayer 做 `scaleY`（贴着被拉的那条边缩放），因此
 * [LayoutCoordinates.transformFrom] 能感知到这个缩放，[ScreenSpaceBackdrop] 就能把它抵消掉。
 */
@Stable
internal class BounceOverscrollEffect : OverscrollEffect {

    /** 累计的回弹量，单位 px；正数 = 顶部下拉，负数 = 底部上拉。 */
    var pullPx by mutableFloatStateOf(0f)
        private set

    /** 滚动容器高度，measure 时更新，用来归一化回弹曲线。 */
    private var containerHeight = 1f

    override val node: DelegatableNode = BounceOverscrollNode(this)

    override val isInProgress: Boolean
        get() = pullPx != 0f

    internal fun updateContainerHeight(height: Float) {
        if (height > 0f) containerHeight = height
    }

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset {
        if (delta.y == 0f) return performScroll(delta)

        val destretchFactor = if (source == NestedScrollSource.UserInput) 1f else 4f

        // 1. 反向拖拽时先把已经拉出来的回弹量收回去。
        var releaseConsumed = 0f
        val currentPull = pullPx
        if (currentPull != 0f && delta.y * currentPull < 0f) {
            val nextPull = currentPull + delta.y * destretchFactor
            if (nextPull * currentPull <= 0f) {
                releaseConsumed = delta.y - nextPull / destretchFactor
                pullPx = 0f
            } else {
                releaseConsumed = delta.y
                pullPx = nextPull
            }
        }

        val remainder = Offset(delta.x, delta.y - releaseConsumed)
        val consumed = performScroll(remainder)
        val leftY = remainder.y - consumed.y

        // 2. 正常滚动到头之后剩下的位移，累计成回弹量。
        if (source == NestedScrollSource.UserInput && abs(leftY) > 0.5f) {
            if (pullPx == 0f || leftY * pullPx > 0f) {
                val limit = containerHeight.coerceAtLeast(1f) * 2.5f
                pullPx = (pullPx + leftY).coerceIn(-limit, limit)
            }
        }

        return Offset(consumed.x, consumed.y + releaseConsumed)
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity,
    ) {
        // Compose 的 performFling 返回的是滚动容器已经消费掉的速度，不是余速。
        // 到顶/底后真正剩余的 velocity - consumed 才是 EdgeEffect 应该吸收的速度。
        val consumed = performFling(velocity)
        val leftoverY = velocity.y - consumed.y

        // A hard fling that reaches an edge gets one small, bounded stretch.
        // Do not inject velocity back into the return spring: that made the
        // stretch overshoot and visibly bounce a second time.
        val kick = if (abs(leftoverY) >= FLING_BOUNCE_THRESHOLD) {
            val strength = ((abs(leftoverY) - FLING_BOUNCE_THRESHOLD) /
                (FLING_PULL_REFERENCE - FLING_BOUNCE_THRESHOLD)).coerceIn(0f, 1f)
            val fraction = FLING_PULL_MIN + strength * (FLING_PULL_MAX - FLING_PULL_MIN)
            sign(leftoverY) * containerHeight * fraction
        } else {
            0f
        }

        val current = pullPx
        val start = when {
            kick == 0f -> current
            current == 0f || current * kick > 0f ->
                if (abs(kick) > abs(current)) kick else current
            else -> current
        }
        if (abs(start) < 0.5f) {
            pullPx = 0f
            return
        }

        // Start at the bounded stretch and return once. Critical damping keeps
        // the value on one side of zero, so there is no secondary bounce.
        pullPx = start
        try {
            animate(
                initialValue = start,
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 1f, stiffness = 320f),
            ) { value, _ ->
                pullPx = value
            }
        } finally {
            pullPx = 0f
        }
    }

    private companion object {
        /** 小于该余速视为普通减速收尾，不触发甩动回弹。 */
        private const val FLING_BOUNCE_THRESHOLD = 380f

        /** 余速达到该值时使用最大起始拉伸。 */
        private const val FLING_PULL_REFERENCE = 9000f

        /** 强甩回弹的起始拉伸占容器高度的比例。 */
        private const val FLING_PULL_MIN = 0.035f
        private const val FLING_PULL_MAX = 0.085f
    }
}

private class BounceOverscrollNode(
    private val effect: BounceOverscrollEffect,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        effect.updateContainerHeight(placeable.height.toFloat())
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(IntOffset.Zero) {
                val raw = effect.pullPx
                if (raw != 0f) {
                    val height = placeable.height.toFloat().coerceAtLeast(1f)
                    val magnitude = abs(raw) / height
                    val progress = (1f - 1f / (1f + magnitude * 2.4f)).coerceIn(0f, 1f)
                    // 只拉长，不整体平移：被拉的那条边贴着容器边，和系统拉伸回弹的观感一致。
                    scaleY = 1f + progress * 0.12f
                    transformOrigin = TransformOrigin(0.5f, if (raw > 0f) 0f else 1f)
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        // 读一次状态：回弹量每帧变化时让此层失效重录，玻璃的 backdrop 才会按新的矩阵重新采样。
        effect.pullPx
        drawContent()
    }
}

internal class BounceOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = BounceOverscrollEffect()

    override fun equals(other: Any?): Boolean = other is BounceOverscrollFactory

    override fun hashCode(): Int = 0x42554F4E
}

/**
 * 自建 LiquidGlassScene：
 * - background 层录成静态底片；
 * - page 层拿到 [ScreenSpaceBackdrop]，玻璃采样时抵消父层形变；
 * - overlay 层（Dock、弹窗）拿到 background + page 的合成底片；
 * - 整个 page 使用 [BounceOverscrollFactory]，替换系统整页 RenderNode 拉伸。
 */
@Composable
internal fun AppleGlassScene(
    background: @Composable BoxScope.() -> Unit,
    page: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val backgroundBackdrop = rememberLayerBackdrop()
    val pageBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backgroundBackdrop, pageBackdrop)
    val screenBackdrop = remember(backgroundBackdrop) { ScreenSpaceBackdrop(backgroundBackdrop) }
    val backgroundScreenBackdrop = remember(backgroundBackdrop) { ScreenSpaceBackdrop(backgroundBackdrop) }
    val overscrollFactory = remember { BounceOverscrollFactory() }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    screenBackdrop.sourceCoordinates = it
                    backgroundScreenBackdrop.sourceCoordinates = it
                }
                .layerBackdrop(backgroundBackdrop),
        ) {
            background()
        }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalGlassBackdrop provides screenBackdrop,
                LocalBackgroundGlassBackdrop provides backgroundScreenBackdrop,
                LocalOverscrollFactory provides overscrollFactory,
            ) {
                Box(Modifier.fillMaxSize().layerBackdrop(pageBackdrop)) {
                    page()
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalGlassBackdrop provides combinedBackdrop,
                LocalBackgroundGlassBackdrop provides backgroundScreenBackdrop,
            ) {
                overlay()
            }
        }
    }
}
