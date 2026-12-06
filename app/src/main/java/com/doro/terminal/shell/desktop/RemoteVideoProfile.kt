package com.doro.terminal.shell.desktop

/**
 * Keeps Xlorie, MediaCodec and the browser viewport on the same quality policy.
 * 1080p-class desktops run at 60 FPS; larger views trade frame rate for sharpness.
 */
internal data class RemoteVideoProfile(
    val frameRate: Int,
    val bitRate: Int,
) {
    val bitRateLabel: String
        get() = "${bitRate / 1_000_000} Mbps"
}

internal object RemoteVideoProfilePolicy {
    /* 上限 = 编码器能稳跑的天花板，不是"给用户看的画质天花板"。
     * 之前卡在 1920×1200 是为了跟手（2560×1600 时 backlog 到 130ms），但代价是
     * 窗口一大就被放大插值、糊得明显。实时投影的正确取舍是：分辨率跟着窗口走，
     * 拥塞时先丢帧/降帧率，而不是砍清晰度。这里放到 2560×1600。 */
    /* 2026-12-06 实测：2560x1596（409 万像素）@30fps 在这台机上编码器扛不住，
     * backlog 堆到 50ms+ → 流控把码率从 20Mbps 砍到 8.8Mbps → 每像素每帧只有
     * 0.072 bit，动态画面（视频/滚动/缩放）糊成一片，同时延迟高。
     * 先退回 1920x1200（231 万像素）做对照：同样 20Mbps 下 bpp 翻倍到 0.29。 */
    const val MAX_WIDTH = 1920
    const val MAX_HEIGHT = 1200
    const val DEFAULT_WIDTH = 1600
    const val DEFAULT_HEIGHT = 900

    private const val FULL_HD_PIXELS = DEFAULT_WIDTH * DEFAULT_HEIGHT
    private const val MAX_FRAME_RATE = 60
    /* 设置里开放到 120；再高对编码器/网络都没有意义。 */
    const val MAX_FRAME_RATE_CEILING = 120
    private const val HIGH_RES_FRAME_RATE = 30
    private const val FULL_HD_BIT_RATE = 16_000_000
    private const val HIGH_RES_BIT_RATE = 20_000_000

    /**
     * @param preferredFps 设置里选的桌面帧率（60/90/120）。高分屏仍然限 30，因为
     *        像素量翻倍后编码器撑不住高帧率；其余情况用用户选的值。
     */
    fun forSize(width: Int, height: Int, preferredFps: Int = MAX_FRAME_RATE): RemoteVideoProfile {
        val pixels = width.toLong() * height.toLong()
        if (pixels > FULL_HD_PIXELS) {
            return RemoteVideoProfile(HIGH_RES_FRAME_RATE, HIGH_RES_BIT_RATE)
        }
        val fps = preferredFps.coerceIn(30, MAX_FRAME_RATE_CEILING)
        /* 帧率越高单位时间像素越多，码率要跟着抬，否则画面糊成一片。 */
        val bitRate = (FULL_HD_BIT_RATE.toLong() * fps / MAX_FRAME_RATE)
            .coerceIn(8_000_000L, 32_000_000L).toInt()
        return RemoteVideoProfile(fps, bitRate)
    }
}
