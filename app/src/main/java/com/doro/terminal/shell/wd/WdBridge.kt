package com.doro.terminal.shell.wd

import android.content.Context
import android.view.Surface
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File

/**
 * WD（Wayland 直连）呈现链的 JNI 边界。
 *
 * 原生库 `libhusk_wd.so` 里同时装着三件东西（见 `app/src/main/cpp/`）：
 *   * `libdisplay_daemon` —— guest 生产者的 fd 中转 broker（本进程线程）；
 *   * `libdisplay_consumer` —— 宿主侧客户端；
 *   * `wd_bridge.c` —— AHardwareBuffer 环 + `ASurfaceTransaction_setBuffer` 上屏。
 *
 * 库是 GPL-3.0（上游 Anland），应用本体仍是 Apache-2.0，两套许可分开标识。
 */
internal object WdBridge {
    /** Linux input 键值 + 动作，供上层直接用。 */
    object Input {
        const val BTN_LEFT = 0x110
        const val BTN_RIGHT = 0x111
        const val BTN_MIDDLE = 0x112
        const val BTN_SIDE = 0x113      // 鼠标侧键「后退」；上游 Anland BUTTON_MAP 同款
        const val BTN_EXTRA = 0x114     // 鼠标侧键「前进」
        const val AXIS_VERTICAL = 0
        const val AXIS_HORIZONTAL = 1
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
    }

    /** guest 视角的默认 socket 路径（proot 映射后与应用侧指向同一个 inode）。 */
    const val GUEST_SOCKET = "/run/husk/display.sock"

    private fun safeKey(sessionKey: String?): String =
        sessionKey?.trim().orEmpty().replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)

    /**
     * Android 的 rootfs 路径本身已经接近 UNIX `sun_path` 的 107 字节上限。
     * 独立应用继续用 `display-guest-<task>.sock` 会在 bind 时被内核截断，
     * host 端落到 `.so`、guest 端却仍连接 `.sock`，表现为永远连不上。
     * 默认桌面保持 `display.sock`；独立任务统一压成 `g-<task>.sock`，
     * host/guest 两侧都由这一个函数生成，保证路径完全一致。
     */
    private fun socketName(sessionKey: String?): String? {
        val safe = safeKey(sessionKey).takeIf { it.isNotEmpty() } ?: return null
        val compact = safe.removePrefix("guest-").ifEmpty { safe }
        val short = if (compact.length <= 14) compact
            else compact.take(6) + Integer.toHexString(compact.hashCode()).take(8)
        return "g-$short.sock"
    }

    private val loadResult: Result<Unit> by lazy {
        runCatching { System.loadLibrary("husk_wd") }
            .onFailure { System.err.println("WdBridge unavailable: ${it.message}") }
    }

    val available: Boolean
        get() = loadResult.isSuccess

    /** 应用侧（宿主文件系统）的 socket 路径，落在 rootfs 内。 */
    fun hostSocketPath(context: Context, sessionKey: String? = null): String {
        val paths = ContainerPaths(context)
        val dir = File(paths.rootfsDir, "run/husk")
        dir.mkdirs()
        val name = socketName(sessionKey) ?: "display.sock"
        return File(dir, name).absolutePath
    }

    /** guest 视角的 socket 路径；默认桌面仍是 display.sock。 */
    fun guestSocketPath(sessionKey: String? = null): String {
        val name = socketName(sessionKey) ?: return GUEST_SOCKET
        return "/run/husk/$name"
    }

    /**
     * 只建监听 socket + 缓冲环。**必须在启动 guest 会话之前调用**：
     * mutter 一启动就连 display.sock，连不上直接 exit 139。
     */
    fun listen(socketPath: String, width: Int, height: Int, refreshHz: Int = 60, sessionId: Long = 0): Boolean {
        if (loadResult.isFailure) return false
        return runCatching { nativeListen(socketPath, width, height, refreshHz, sessionId) }
            .getOrElse { false }
    }

    /**
     * 把已经在跑的呈现链接到 Surface 上；可重复调用。
     *
     * [hostPresentNewgen] 在 Mali 上默认开启；只有权威 kbase 探针明确判定旧代
     * （arch<=9 且选择旧 ICD）时才关闭，回到已验证的 direct 链路。此时 guest
     * 渲染到宿主自有线性 AHB 环，再由 GL + eglSwapBuffers 输出到 SurfaceView，
     * 让 gralloc cache sync 和 Android render fence 都由宿主接上。
     */
    fun attach(surface: Surface, hostPresentNewgen: Boolean = false, targetFps: Int = 0, sessionId: Long = 0): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeAttach(surface, hostPresentNewgen, targetFps, sessionId) }
            .getOrElse { false }
    }

    /**
     * 远程呈现：把 MediaCodec 的 input Surface 交给 native 层当 guest 的渲染目标。
     *
     * 和 [attach] 共用同一条零拷贝路径（dequeue 消费者 buffer → 把 dma-buf fd 交给
     * guest → 帧完成带 fence queue 回去），只是队列换成编码器的：编码器读到的就是
     * guest 刚画完的那块内存。同一时刻只能有一个目标，挂上远程期间本地 SurfaceView
     * 不出图，[detachRemote] 之后恢复。
     */
    fun attachRemote(surface: Surface, width: Int, height: Int, bufferCount: Int = 3, sessionId: Long = 0): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeAttachRemote(surface, width, height, bufferCount, sessionId) }
            .getOrElse { false }
    }

    /** 取帧端帧率闸门：不设就等于不限速，guest 会按消费者请求的全速渲染（实测 150fps），
     *  编码器吃不下就一路积压到几秒。attach 之前按编码器 profile 调用一次。 */
    fun setRemoteTargetFps(fps: Int, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeSetTargetFps(fps, sessionId) }
    }

    fun detachRemote(sessionId: Long = 0): Boolean {
        if (loadResult.isFailure) return false
        return runCatching { nativeDetachRemote(sessionId) }.getOrElse { false }
    }

    // ---- 输入：走 anland 协议自带的虚拟输入设备通道（guest 没有 /dev/uinput）----

    /** 指针绝对位置 + 相对位移，单位是**桌面缓冲像素**。 */
    fun pointerMotion(x: Float, y: Float, dx: Float = 0f, dy: Float = 0f, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativePointerMotion(x, y, dx, dy, sessionId) }
    }

    /** [button] 用 Linux input 码：左键 0x110(272)、右键 0x111、中键 0x112、侧键 0x113/0x114。 */
    fun pointerButton(button: Int, pressed: Boolean, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativePointerButton(button, pressed, sessionId) }
    }

    /**
     * 滚轮。[value] 走连续轴（mutter → clutter 的 continuous scroll，
     * 10 个单位 ≈ 一格）；[discrete] 是整格数，mutter 用它合成 wl_pointer
     * 的 axis_discrete，Xwayland / GTK 应用按格滚。
     */
    fun pointerAxis(axis: Int, value: Float, discrete: Int = 0, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativePointerAxis(axis, value, discrete, sessionId) }
    }

    /** 剪贴板：注册原生事件线程的回调目标，对象需有 nativeSetClipboardText(String)。 */
    fun setClipboardTarget(target: Any?, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeSetClipboardTarget(target, sessionId) }
    }

    /** 剪贴板：安卓 → 桌面，raw UTF-8 字节。0 = 已提交。 */
    fun sendClipboard(utf8: ByteArray, sessionId: Long = 0): Int {
        if (loadResult.isFailure) return -1
        return runCatching { nativeSendClipboard(utf8, sessionId) }.getOrDefault(-1)
    }

    /** 系统输入法（手机软键盘）：安卓 → 桌面，raw UTF-8。0 = 已提交。 */
    fun textInput(utf8: ByteArray, sessionId: Long = 0): Int {
        if (loadResult.isFailure) return -1
        return runCatching { nativeTextInput(utf8, sessionId) }.getOrDefault(-1)
    }

    /** 一批触摸点结束（anland 的 TOUCH_FRAME）。 */
    fun touchFrame(sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeTouchFrame(sessionId) }
    }

    fun touch(action: Int, x: Float, y: Float, id: Int = 0, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeTouch(action, x, y, id, sessionId) }
    }

    fun key(action: Int, keycode: Int, sessionId: Long = 0) {
        if (loadResult.isFailure) {
            android.util.Log.w("LinuxHubWD", "key($action,$keycode) 丢弃：bridge 未加载")
            return
        }
        val rc = runCatching { nativeKey(action, keycode, sessionId) }
            .getOrElse { -999 }
        // 返回值非 0 = 没进事件队列（guest 侧收不到）。排查"键发出去了但没反应"就看这行。
        if (rc != 0) {
            android.util.Log.w("LinuxHubWD", "key($action,$keycode) push 失败 rc=$rc")
        }
    }

    /** 设置桌面渲染分辨率（与 SurfaceView 显示尺寸解耦，显示由视口等比缩放）。 */
    fun setDesktopSize(width: Int, height: Int, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeSetDesktopSize(width, height, sessionId) }
    }

    /** 只更新视口矩形（Surface 坐标系），不拆层、不重连。 */
    fun setViewport(left: Int, top: Int, right: Int, bottom: Int, sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeSetViewport(left, top, right, bottom, sessionId) }
    }

    /** 只摘 Surface，监听和 guest 会话继续。 */
    fun detach(sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeDetach(sessionId) }
    }

    fun start(surface: Surface, socketPath: String, width: Int, height: Int, refreshHz: Int = 60, sessionId: Long = 0): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeStart(surface, socketPath, width, height, refreshHz, sessionId) }
            .getOrElse { false }
    }

    fun stop(sessionId: Long = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeStop(sessionId) }
    }

    fun isRunning(sessionId: Long = 0): Boolean =
        loadResult.isSuccess && runCatching { nativeIsRunning(sessionId) }.getOrDefault(false)

    fun isConnected(sessionId: Long = 0): Boolean =
        loadResult.isSuccess && runCatching { nativeIsConnected(sessionId) }.getOrDefault(false)

    fun frameCount(sessionId: Long = 0): Long =
        if (loadResult.isSuccess) runCatching { nativeFrameCount(sessionId) }.getOrDefault(0L) else 0L

    fun bufferCount(sessionId: Long = 0): Int =
        if (loadResult.isSuccess) runCatching { nativeBufferCount(sessionId) }.getOrDefault(0) else 0

    private external fun nativeListen(
        socketPath: String,
        width: Int,
        height: Int,
        refreshHz: Int,
        sessionId: Long,
    ): Boolean

    private external fun nativeAttach(surface: Surface, hostPresentNewgen: Boolean, targetFps: Int, sessionId: Long): Boolean

    private external fun nativeAttachRemote(
        surface: Surface,
        width: Int,
        height: Int,
        bufferCount: Int,
        sessionId: Long,
    ): Boolean

    private external fun nativeSetTargetFps(fps: Int, sessionId: Long)

    private external fun nativeDetachRemote(sessionId: Long): Boolean

    private external fun nativeDetach(sessionId: Long): Boolean

    private external fun nativePresentDiag(sessionId: Long): String

    /** 呈现线程现场：每个 HuskWDPresent 的线程状态、卡住的系统调用、内核等待点。 */
    fun presentDiag(sessionId: Long = 0): String = runCatching { nativePresentDiag(sessionId) }.getOrDefault("unavailable")

    private external fun nativePointerMotion(x: Float, y: Float, dx: Float, dy: Float, sessionId: Long): Int

    private external fun nativePointerButton(button: Int, pressed: Boolean, sessionId: Long): Int

    private external fun nativePointerAxis(axis: Int, value: Float, discrete: Int, sessionId: Long): Int

    private external fun nativeSetViewport(left: Int, top: Int, right: Int, bottom: Int, sessionId: Long): Boolean

    private external fun nativeSetDesktopSize(width: Int, height: Int, sessionId: Long)

    private external fun nativeTouch(action: Int, x: Float, y: Float, pointerId: Int, sessionId: Long): Int

    private external fun nativeSetClipboardTarget(target: Any?, sessionId: Long)

    private external fun nativeSendClipboard(data: ByteArray, sessionId: Long): Int

    private external fun nativeTextInput(data: ByteArray, sessionId: Long): Int

    private external fun nativeTouchFrame(sessionId: Long): Int

    private external fun nativeKey(action: Int, keycode: Int, sessionId: Long): Int

    private external fun nativeStart(
        surface: Surface,
        socketPath: String,
        width: Int,
        height: Int,
        refreshHz: Int,
        sessionId: Long,
    ): Boolean

    private external fun nativeStop(sessionId: Long)

    private external fun nativeIsRunning(sessionId: Long): Boolean

    private external fun nativeIsConnected(sessionId: Long): Boolean

    private external fun nativeFrameCount(sessionId: Long): Long

    private external fun nativeBufferCount(sessionId: Long): Int
}
