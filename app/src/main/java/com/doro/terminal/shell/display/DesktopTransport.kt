package com.doro.terminal.shell.display

import android.view.Surface
import com.doro.terminal.shell.x11.X11State

/**
 * 桌面传输层的统一边界。
 *
 * 两种实现：
 *   * [com.doro.terminal.shell.x11.LorieX11Runtime] —— X11（Xlorie）呈现链；
 *   * [com.doro.terminal.shell.wd.WdRuntime] —— WD（Wayland 直连，Anland 协议）。
 *
 * 上层（桌面会话、远程桌面、UI）只依赖本接口，不再绑定 X11 实现。
 */
interface DesktopTransport {
    /** `"wd"` 或 `"x11"`，用于选择 guest 侧会话启动方式。 */
    val backend: String

    val state: X11State

    /** X11 的 DISPLAY；WD 下为空串（没有 X server）。 */
    val display: String

    fun start()
    fun stop()

    fun connectHeadless(width: Int, height: Int)
    fun sendHeadlessWindowSize(width: Int, height: Int)
    fun ensureHeadlessSize(width: Int, height: Int)
    fun attachedSize(): Pair<Int, Int>?
    fun isDesktopFrameReady(): Boolean

    /** 等到第一帧或超时。返回实现自定义的状态对象，调用方只关心是否抛错。 */
    fun awaitFirstDesktopFrame(timeoutMs: Long = 45_000L): Any?

    fun markInputControllerReady(ready: Boolean)

    /** 把一块 Surface 交给呈现链（X11 或 WD 各自的实现）。 */
    fun attachSurface(surface: Surface, width: Int, height: Int, densityDpi: Int)
    fun resize(width: Int, height: Int, densityDpi: Int)
    fun detachSurface()
    fun attachRemoteSurface(surface: Surface, width: Int, height: Int)
    fun detachRemoteSurface()
}
