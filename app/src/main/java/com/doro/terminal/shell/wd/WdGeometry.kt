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
        /* 不要恢复全局 32/16 客户区对齐：它会同时改变 Qualcomm 与 MediaTek
         * 在 exact/custom/scaled 下的桌面尺寸。新代 Mali 已由宿主 AHB 呈现链路处理；
         * 早期 9400E/9500S 小窗 139 与 AFBC/WSI pitch 仅保留为历史诊断记录。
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
        // Anland/WD 正规分辨率规则：桌面缓冲该多少就多少。
        // native 模式下桌面尺寸=视图尺寸，天然铺满；
        // exact/custom/scaled 保持设置分辨率，由视口按比例映射：
        //   displayStretch=true  -> 铺满（比例失真时拉伸）
        //   displayStretch=false -> 等比缩放居中留边
        val stretch = WdSettings.displayStretch(prefs)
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
