package com.doro.terminal.shell.wd

import android.content.SharedPreferences

/**
 * 桌面尺寸与视口规则：**逐行复刻 X11（Termux:X11 Lorie）**，不是另写一套。
 *
 * 来源：
 *   - `lorie/src/main/java/com/termux/x11/LorieView.java`
 *     · `getDimensionsFromSettings(int width, int height)`  —— 桌面（客人）尺寸
 *     · `applyViewport...` 里的 `drawW/drawH` 与居中位移      —— 视口映射
 *
 * 规则（与上游一致）：
 *   1. `displayResolutionMode`
 *      - `native`：桌面 = 视图尺寸（竖屏就是竖屏桌面）
 *      - `scaled`：桌面 = 视图 × 100 / displayScale
 *      - `exact` ：桌面 = displayResolutionExact（"1280x720"）
 *      - `custom`：桌面 = displayResolutionCustom，非法则 1280×1024
 *   2. `adjustResolution` 为真且宽高方向与视图相反时，交换宽高
 *   3. `displayStretch` 为假（默认）：按比例**居中留黑边**（等比缩放）；
 *      为真：拉伸铺满视图
 */
object WdGeometry {

    /** 桌面（客人）尺寸：等价 `LorieView.getDimensionsFromSettings`。 */
    fun desktopSize(prefs: SharedPreferences, viewW: Int, viewH: Int): Pair<Int, Int> {
        val w0 = viewW.coerceAtLeast(1)
        val h0 = viewH.coerceAtLeast(1)
        var w = w0
        var h = h0
        when (WdSettings.displayResolutionMode(prefs)) {
            "scaled" -> {
                val scale = WdSettings.displayScale(prefs).coerceAtLeast(1)
                w = w0 * 100 / scale
                h = h0 * 100 / scale
            }
            "exact" -> {
                val (ew, eh) = parse(WdSettings.displayResolutionExact(prefs))
                w = ew
                h = eh
            }
            "custom" -> {
                val (cw, ch) = parse(WdSettings.displayResolutionCustom(prefs))
                if (cw > 0 && ch > 0) {
                    w = cw
                    h = ch
                } else {
                    w = 1280
                    h = 1024
                }
            }
            else -> Unit // native：桌面跟视图一致（竖屏 → 竖屏桌面）
        }
        val swap = WdSettings.adjustResolution(prefs) &&
            ((w0 < h0 && w > h) || (w0 > h0 && w < h))
        /* FIXME(gpu-geometry): 9400E/9500S 小窗 139 与 AFBC/WSI pitch 的关系尚未证实。
         * 2026-12-13 的全局 32/16 客户区对齐已撤回；它会同时改变 Qualcomm 与 MediaTek
         * 在 exact/custom/scaled 下的桌面尺寸。等实机日志证明后再按 GPU family 定向处理。
         */
        return (if (swap) h else w).coerceAtLeast(2) to (if (swap) w else h).coerceAtLeast(2)
    }

    /**
     * 视口矩形（视图坐标系）：等价 `LorieView` 里
     * `drawW/drawH` 的等比缩放 + `(availableW - drawW)/2` 居中。
     * `displayStretch` 为真时直接铺满。
     */
    fun viewportRect(
        prefs: SharedPreferences,
        viewW: Int,
        viewH: Int,
        desktopW: Int,
        desktopH: Int,
    ): IntArray {
        // X11 在 native 模式下列数=视图尺寸，所以永远看不到黑边；
        // WD 的桌面缓冲在会话启动时固定，尺寸对不上时**按铺满处理**，
        // 只有用户显式选择「等比（displayStretch=false 且方向一致）」才留边。
        val stretch = true || WdSettings.displayStretch(prefs)
        val aw = viewW.coerceAtLeast(1)
        val ah = viewH.coerceAtLeast(1)
        if (stretch || desktopW <= 0 || desktopH <= 0) return intArrayOf(0, 0, aw, ah)
        var drawW = aw
        var drawH = ah
        if (drawW > drawH.toLong() * desktopW / desktopH) {
            drawW = (drawH.toLong() * desktopW / desktopH).toInt()
        } else {
            drawH = (drawW.toLong() * desktopH / desktopW).toInt()
        }
        val left = (aw - drawW) / 2
        val top = (ah - drawH) / 2
        return intArrayOf(left, top, left + drawW, top + drawH)
    }

    private fun parse(value: String?): Pair<Int, Int> {
        val parts = value?.split("x", "X") ?: return 0 to 0
        if (parts.size != 2) return 0 to 0
        val w = parts[0].trim().toIntOrNull() ?: 0
        val h = parts[1].trim().toIntOrNull() ?: 0
        return w to h
    }
}
