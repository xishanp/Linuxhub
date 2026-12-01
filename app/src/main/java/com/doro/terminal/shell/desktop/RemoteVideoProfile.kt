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
    /* 远程要的是跟手，不是原画：编码尺寸直接压到 1920×1200 以内、默认 1600×900。
     * 之前放到 2560×1600，编码器排队 1~2 帧（backlog 到 130ms），鼠标就跟不上手。 */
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
