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
        const val AXIS_VERTICAL = 0
        const val AXIS_HORIZONTAL = 1
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
    }

    /** guest 视角的 socket 路径（proot 映射后与应用侧指向同一个 inode）。 */
    const val GUEST_SOCKET = "/run/husk/display.sock"

    private val loadResult: Result<Unit> by lazy {
        runCatching { System.loadLibrary("husk_wd") }
            .onFailure { System.err.println("WdBridge unavailable: ${it.message}") }
    }

    val available: Boolean
        get() = loadResult.isSuccess

    /** 应用侧（宿主文件系统）的 socket 路径，落在 rootfs 内。 */
    fun hostSocketPath(context: Context): String {
        val paths = ContainerPaths(context)
        val dir = File(paths.rootfsDir, "run/husk")
        dir.mkdirs()
        return File(dir, "display.sock").absolutePath
    }

    /**
     * 只建监听 socket + 缓冲环。**必须在启动 guest 会话之前调用**：
     * mutter 一启动就连 display.sock，连不上直接 exit 139。
     */
    fun listen(socketPath: String, width: Int, height: Int, refreshHz: Int = 60): Boolean {
        if (loadResult.isFailure) return false
        return runCatching { nativeListen(socketPath, width, height, refreshHz) }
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
    fun attach(surface: Surface, hostPresentNewgen: Boolean = false, targetFps: Int = 0): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeAttach(surface, hostPresentNewgen, targetFps) }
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
    fun attachRemote(surface: Surface, width: Int, height: Int, bufferCount: Int = 3): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeAttachRemote(surface, width, height, bufferCount) }
            .getOrElse { false }
    }

    /** 取帧端帧率闸门：不设就等于不限速，guest 会按消费者请求的全速渲染（实测 150fps），
     *  编码器吃不下就一路积压到几秒。attach 之前按编码器 profile 调用一次。 */
    fun setRemoteTargetFps(fps: Int) {
        if (loadResult.isFailure) return
        runCatching { nativeSetTargetFps(fps) }
    }

    fun detachRemote(): Boolean {
        if (loadResult.isFailure) return false
        return runCatching { nativeDetachRemote() }.getOrElse { false }
    }

    // ---- 输入：走 anland 协议自带的虚拟输入设备通道（guest 没有 /dev/uinput）----

    /** 指针绝对位置 + 相对位移，单位是**桌面缓冲像素**。 */
    fun pointerMotion(x: Float, y: Float, dx: Float = 0f, dy: Float = 0f) {
        if (loadResult.isFailure) return
        runCatching { nativePointerMotion(x, y, dx, dy) }
    }

    /** [button] 用 Linux input 码：左键 0x110(272)、右键 0x111、中键 0x112。 */
    fun pointerButton(button: Int, pressed: Boolean) {
        if (loadResult.isFailure) return
        runCatching { nativePointerButton(button, pressed) }
    }

    /**
     * 滚轮。[value] 走连续轴（mutter → clutter 的 continuous scroll，
     * 10 个单位 ≈ 一格）；[discrete] 是整格数，mutter 用它合成 wl_pointer
     * 的 axis_discrete，Xwayland / GTK 应用按格滚。
     */
    fun pointerAxis(axis: Int, value: Float, discrete: Int = 0) {
        if (loadResult.isFailure) return
        runCatching { nativePointerAxis(axis, value, discrete) }
    }

    /** 剪贴板：注册原生事件线程的回调目标，对象需有 nativeSetClipboardText(String)。 */
    fun setClipboardTarget(target: Any?) {
        if (loadResult.isFailure) return
        runCatching { nativeSetClipboardTarget(target) }
    }

    /** 剪贴板：安卓 → 桌面，raw UTF-8 字节。0 = 已提交。 */
    fun sendClipboard(utf8: ByteArray): Int {
        if (loadResult.isFailure) return -1
        return runCatching { nativeSendClipboard(utf8) }.getOrDefault(-1)
    }

    /** 系统输入法（手机软键盘）：安卓 → 桌面，raw UTF-8。0 = 已提交。 */
    fun textInput(utf8: ByteArray): Int {
        if (loadResult.isFailure) return -1
        return runCatching { nativeTextInput(utf8) }.getOrDefault(-1)
    }

    /** 一批触摸点结束（anland 的 TOUCH_FRAME）。 */
    fun touchFrame() {
        if (loadResult.isFailure) return
        runCatching { nativeTouchFrame() }
    }

    fun touch(action: Int, x: Float, y: Float, id: Int = 0) {
        if (loadResult.isFailure) return
        runCatching { nativeTouch(action, x, y, id) }
    }

    fun key(action: Int, keycode: Int) {
        if (loadResult.isFailure) {
            android.util.Log.w("LinuxHubWD", "key($action,$keycode) 丢弃：bridge 未加载")
            return
        }
        val rc = runCatching { nativeKey(action, keycode) }
            .getOrElse { -999 }
        // 返回值非 0 = 没进事件队列（guest 侧收不到）。排查"键发出去了但没反应"就看这行。
        if (rc != 0) {
            android.util.Log.w("LinuxHubWD", "key($action,$keycode) push 失败 rc=$rc")
        }
    }

    /** 只更新视口矩形（Surface 坐标系），不拆层、不重连。 */
    fun setViewport(left: Int, top: Int, right: Int, bottom: Int) {
        if (loadResult.isFailure) return
        runCatching { nativeSetViewport(left, top, right, bottom) }
    }

    /** 只摘 Surface，监听和 guest 会话继续。 */
    fun detach() {
        if (loadResult.isFailure) return
        runCatching { nativeDetach() }
    }

    fun start(surface: Surface, socketPath: String, width: Int, height: Int, refreshHz: Int = 60): Boolean {
        if (loadResult.isFailure || !surface.isValid) return false
        return runCatching { nativeStart(surface, socketPath, width, height, refreshHz) }
            .getOrElse { false }
    }

    fun stop() {
        if (loadResult.isFailure) return
        runCatching { nativeStop() }
    }

    fun isRunning(): Boolean =
        loadResult.isSuccess && runCatching { nativeIsRunning() }.getOrDefault(false)

    fun isConnected(): Boolean =
        loadResult.isSuccess && runCatching { nativeIsConnected() }.getOrDefault(false)

    fun frameCount(): Long =
        if (loadResult.isSuccess) runCatching { nativeFrameCount() }.getOrDefault(0L) else 0L

    fun bufferCount(): Int =
        if (loadResult.isSuccess) runCatching { nativeBufferCount() }.getOrDefault(0) else 0

    private external fun nativeListen(
        socketPath: String,
        width: Int,
        height: Int,
        refreshHz: Int,
    ): Boolean

    private external fun nativeAttach(surface: Surface, hostPresentNewgen: Boolean, targetFps: Int): Boolean

    private external fun nativeAttachRemote(
        surface: Surface,
        width: Int,
        height: Int,
        bufferCount: Int,
    ): Boolean

    private external fun nativeSetTargetFps(fps: Int)

    private external fun nativeDetachRemote(): Boolean

    private external fun nativeDetach(): Boolean

    private external fun nativePresentDiag(): String

    /** 呈现线程现场：每个 HuskWDPresent 的线程状态、卡住的系统调用、内核等待点。 */
    fun presentDiag(): String = runCatching { nativePresentDiag() }.getOrDefault("unavailable")

    private external fun nativePointerMotion(x: Float, y: Float, dx: Float, dy: Float): Int

    private external fun nativePointerButton(button: Int, pressed: Boolean): Int

    private external fun nativePointerAxis(axis: Int, value: Float, discrete: Int): Int

    private external fun nativeSetViewport(left: Int, top: Int, right: Int, bottom: Int): Boolean

    private external fun nativeTouch(action: Int, x: Float, y: Float, pointerId: Int): Int

    private external fun nativeSetClipboardTarget(target: Any?)

    private external fun nativeSendClipboard(data: ByteArray): Int

    private external fun nativeTextInput(data: ByteArray): Int

    private external fun nativeTouchFrame(): Int

    private external fun nativeKey(action: Int, keycode: Int): Int

    private external fun nativeStart(
        surface: Surface,
        socketPath: String,
        width: Int,
        height: Int,
        refreshHz: Int,
    ): Boolean

    private external fun nativeStop()

    private external fun nativeIsRunning(): Boolean

    private external fun nativeIsConnected(): Boolean

    private external fun nativeFrameCount(): Long

    private external fun nativeBufferCount(): Int
}
