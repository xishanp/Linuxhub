package com.java.myapplication

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * 桌面 SurfaceView 的容器：只管“这个 View 摆在哪、多大”，完全不依赖 Compose 约束。
 *
 * 两种呈现路径对 View 尺寸的要求是相反的：
 *
 *  * **宿主 AHB 呈现（新代 Mali，默认）**：子 View 永远铺满整个容器；黑边由 native
 *    在画布里按视口矩形刷黑（`wd_bridge.c` 的 `remote_blit` + `nativeSetViewport`）。
 *    这和上游 Lorie 的模型一致：View 一直全屏，视口只在渲染层和输入变换里出现。
 *
 *  * **direct 路径（旧代 Mali / 高通，BufferQueue 由 SurfaceFlinger 缩放）**：宿主
 *    没法在缓冲里画黑边，只能让子 View 本身等于等比视口矩形（黑边就是容器底色），
 *    SurfaceFlinger 再把桌面缓冲缩放到这个矩形。
 *
 * 208 的错位（View 被摆到 660,-660）就是因为用 Compose 的 `BoxWithConstraints`
 * 约束去算尺寸+居中：从主页竖屏切进桌面时拿到的是旧的竖屏约束（1080x2400），
 * 在 2400x1080 的容器里居中就成了那样。这里所有计算都用 `onMeasure/onLayout`
 * 当下的真实宽高，转屏/分屏/系统栏变化都会立刻按新尺寸重排。
 */
class WdDesktopLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /**
     * 返回子 View 在容器内的矩形 `[left, top, right, bottom]`；
     * `null` = 铺满整个容器（宿主 AHB 路径）。
     */
    var childRectProvider: ((width: Int, height: Int) -> IntArray?)? = null

    private fun rectFor(w: Int, h: Int): IntArray? {
        val r = childRectProvider?.invoke(w, h) ?: return null
        if (r.size < 4 || r[2] <= r[0] || r[3] <= r[1]) return null
        return r
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val r = rectFor(w, h)
        val cw = (if (r == null) w else r[2] - r[0]).coerceAtLeast(1)
        val ch = (if (r == null) h else r[3] - r[1]).coerceAtLeast(1)
        val child: View? = if (childCount > 0) getChildAt(0) else null
        child?.measure(
            MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val child: View? = if (childCount > 0) getChildAt(0) else null
        if (child == null) return
        val r = rectFor(w, h)
        if (r == null) {
            child.layout(0, 0, w, h)
        } else {
            child.layout(r[0], r[1], r[2], r[3])
        }
    }

    fun addDesktopView(child: View) {
        addView(child, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
}
