package com.doro.terminal.shell.wd

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.doro.terminal.shell.desktop.GuestCursor
import android.view.Surface
import com.doro.terminal.shell.display.DesktopTransport
import com.doro.terminal.shell.linux.DeviceGpuProbe
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.x11.X11Runtime
import com.doro.terminal.shell.x11.X11State
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WD（Wayland 直连）桌面传输层。
 *
 * 与 X11 实现的差别只在传输：guest 里的合成器把每帧渲染进宿主提供的
 * dma-buf，宿主用 `ASurfaceTransaction_setBuffer` 直接交给 SurfaceFlinger，
 * 没有位图拷贝、没有 X 协议往返、没有软件合成。
 *
 * 输入仍然走应用原有的 uinput → libinput 通道（guest 里的 mutter 自己捡），
 * 这里不重复实现。
 */
class WdRuntime(context: Context) : X11Runtime, DesktopTransport {
    companion object {
        private const val TAG = "LinuxHubWD"
        const val BACKEND = "wd"

        /** 桌面呈现默认刷新率；设置里可改 60 / 90 / 120。 */
        const val DEFAULT_REFRESH_HZ = 60

        /** 设置项 key：桌面帧率。建 ring 时写进 producer 的 screen info。 */
        private const val PREF_DESKTOP_FPS = "desktopFps"

        /**
         * 设置里的桌面帧率。返回 0 = 「不限」：不给人为上限，让链路跑满设备能力。
         */
        fun refreshHzOf(context: Context): Int = runCatching {
            val raw = android.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_DESKTOP_FPS, DEFAULT_REFRESH_HZ.toString())
                ?.toIntOrNull() ?: DEFAULT_REFRESH_HZ
            if (raw <= 0) 0 else raw.coerceIn(30, 120)
        }.getOrDefault(DEFAULT_REFRESH_HZ)

        /** 「不限」时给 guest 的刷新提示：取一个足够高的值，等于不 pacing。 */
        const val UNBOUNDED_HINT_HZ = 240

        /** Wait for the guest's complete kbase probe before choosing the first presenter. */
        private const val GPU_SELECTION_WAIT_MS = 5_000L
        private const val GPU_SELECTION_POLL_MS = 50L
    }

    data class Status(
        val running: Boolean,
        val connected: Boolean,
        val frames: Long,
        val buffers: Int,
        val width: Int,
        val height: Int,
    ) {
        val firstFrameReady: Boolean get() = frames > 0
    }

    private val appContext = context.applicationContext
    /** 本会话的目标刷新率：建 ring 时给 guest，同时申请给 SurfaceView。 */
    private val refreshHz: Int = refreshHzOf(appContext)

    /** 真正写进 screen info 的刷新提示：不限时给 240，等于不按固定节拍 pacing。 */
    private val renderHintHz: Int = if (refreshHz == 0) UNBOUNDED_HINT_HZ else refreshHz
    private val socketPath = WdBridge.hostSocketPath(appContext)
    private val started = AtomicBoolean(false)
    private val clipboard = WdClipboard(context.applicationContext)

    override val backend: String = BACKEND
    override val display: String = ""
    override var state: X11State = X11State.STOPPED
        private set

    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var density = 160
    @Volatile private var surface: Surface? = null
    @Volatile private var hostPresentNewgen = false
    private val selectionWaitStarted = AtomicBoolean(false)
    @Volatile private var selectionWaitCompleted = false

    override fun start() {
        if (!WdBridge.available) {
            state = X11State.FAILED
            Log.e(TAG, "libhusk_wd.so 不可用")
            throw IllegalStateException("WD 原生库不可用")
        }
        started.set(true)
        state = X11State.RUNNING_HEADLESS
        Log.i(TAG, "WD 传输层就绪 socket=$socketPath (guest 侧 ${WdBridge.GUEST_SOCKET})")
    }

    override fun connectHeadless(width: Int, height: Int) {
        ensureHeadlessSize(width, height)
    }

    override fun ensureHeadlessSize(width: Int, height: Int) {
        this.width = width
        this.height = height
        // 监听必须在这里就建好：桌面会话紧接着就会连 display.sock。
        // 桌面渲染分辨率在建环时固定，旋转只是把同一份画面缩放到新的 Surface 上，
        // 所以这里不重建 ring（重建会把 producer 已经推上来的 dmabuf 全部作废）。
        ensureListening()
    }

    /** 确保 display.sock 已经在听。返回是否就绪。 */
    private fun ensureListening(): Boolean {
        if (WdBridge.isRunning()) return true
        if (!started.get() || width <= 0 || height <= 0) return false
        return if (WdBridge.listen(socketPath, width, height, renderHintHz)) {
            // 剪贴板回调目标要在 producer 连上之前注册好，否则第一条
            // OUTPUT_EVENT 到了却没人接。
            WdBridge.setClipboardTarget(clipboard)
            clipboard.startListening()
            state = X11State.RUNNING_HEADLESS
            Log.i(TAG, "WD 监听就绪 ${width}x${height}@${renderHintHz}${if (refreshHz == 0) "(不限)" else ""} socket=$socketPath")
            true
        } else {
            state = X11State.FAILED
            Log.e(TAG, "WD 监听创建失败 socket=$socketPath")
            false
        }
    }

    override fun sendHeadlessWindowSize(width: Int, height: Int) {
        ensureHeadlessSize(width, height)
    }

    override fun attachedSize(): Pair<Int, Int>? =
        if (state == X11State.RUNNING_ATTACHED && width > 0 && height > 0) width to height else null

    override fun isDesktopFrameReady(): Boolean = WdBridge.frameCount() > 0

    override fun awaitFirstDesktopFrame(timeoutMs: Long): Any {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (WdBridge.frameCount() > 0) return status()
            Thread.sleep(50)
        }
        throw IllegalStateException(
            "WD 首帧超时（${timeoutMs}ms）：running=${WdBridge.isRunning()} " +
                "connected=${WdBridge.isConnected()} buffers=${WdBridge.bufferCount()}"
        )
    }

    override fun markInputControllerReady(ready: Boolean) {
        // 输入不经过 WD 协议；保留接口以兼容桌面 UI 的调用点。
    }

    override fun attachRemoteSurface(surface: Surface, width: Int, height: Int) {
        /* 零拷贝接管：编码器的 input Surface 直接当 guest 的渲染目标，和 SurfaceView
         * 走同一条 dequeue → 交 fd → queue 的路径。挂上之后本地不出图（一次只有
         * 一个环），detach 之后恢复。 */
        val taken = WdBridge.attachRemote(surface, width, height)
        if (taken) {
            /* 只用 guest 原生光标：宿主鼠标给出的就是**绝对**坐标，直接控制 guest 的
             * 那个指针。所以这里必须保证 guest 的光标主题是它自己的（早期"本地光标"
             * 那套把主题换成了透明，会留下"看不见的指针 + 浏览器自己画的箭头"，
             * 也就是用户看到的两个鼠标）。restore() 幂等：没改过就什么都不做。 */
            Thread { runCatching { GuestCursor.restore(appContext) } }.apply { isDaemon = true }.start()
            Log.i(TAG, "WD 远程呈现已接管 ${width}x$height（零拷贝，编码器直接读 guest 的 buffer）")
        } else {
            Log.e(TAG, "WD 远程呈现接管失败：编码器 Surface 没接上（见 native 日志）")
        }
    }

    override fun detachRemoteSurface() {
        if (WdBridge.detachRemote()) {
            Log.i(TAG, "WD 远程呈现已释放，回到本地 SurfaceView")
        }
    }

    /** 设置页的 prefs（与 X11 同一份键名，规则见 [WdGeometry]）。 */
    private val prefs get() = android.preference.PreferenceManager.getDefaultSharedPreferences(appContext)

    private fun applyViewport(viewW: Int, viewH: Int) {
        // 桌面缓冲尺寸以环尺寸为准（native 由 start() 时的尺寸决定）。
        val dw = if (width > 0) width else viewW
        val dh = if (height > 0) height else viewH
        val r = WdGeometry.viewportRect(prefs, viewW, viewH, dw, dh)
        WdBridge.setViewport(r[0], r[1], r[2], r[3])
    }

    /**
     * Read the newest authoritative kbase probe selection emitted by the guest
     * session shell. The host-present backend is never selected from a device
     * name or a speculative GPU list.
     */
    private fun selectedGpu(): WdGpuSelection? = runCatching {
        val manager = LinuxContainerManager(appContext)
        if (!manager.isInitialized()) return@runCatching null
        val log = manager.resolveContainerFile("/tmp/doro-gpu-selection.log", mustExist = false)
        WdGpuSelectionLog.latest(log)
    }.getOrNull()

    private fun waitForSelectionThenAttach(
        surface: Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
    ) {
        try {
            val deadline = System.nanoTime() + GPU_SELECTION_WAIT_MS * 1_000_000L
            while (System.nanoTime() < deadline) {
                if (!surface.isValid || this.surface !== surface || !started.get()) return
                if (selectedGpu()?.isAuthoritativeArch == true) {
                    selectionWaitCompleted = true
                    Handler(Looper.getMainLooper()).post {
                        if (surface.isValid && this.surface === surface) {
                            attachSurfaceInternal(surface, width, height, densityDpi, waitForProbe = false)
                        }
                    }
                    return
                }
                Thread.sleep(GPU_SELECTION_POLL_MS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }
        /* A broken/missing probe must not leave the desktop permanently black.
         * The desktop is new-driver-first, so timeout means the safe default is
         * the new host-AHB presenter, not the old direct path. */
        selectionWaitCompleted = true
        Log.w(TAG, "GPU selection probe timed out; using newgen host-present default")
        Handler(Looper.getMainLooper()).post {
            if (surface.isValid && this.surface === surface) {
                attachSurfaceInternal(surface, width, height, densityDpi, waitForProbe = false)
            }
        }
    }

    private fun scheduleSelectionWait(
        surface: Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
    ) {
        if (!selectionWaitStarted.compareAndSet(false, true)) return
        Thread(
            { waitForSelectionThenAttach(surface, width, height, densityDpi) },
            "WdGpuSelectionWait",
        ).apply {
            isDaemon = true
            start()
        }
    }

    override fun attachSurface(surface: Surface, width: Int, height: Int, densityDpi: Int) {
        attachSurfaceInternal(surface, width, height, densityDpi, waitForProbe = true)
    }

    private fun attachSurfaceInternal(
        surface: Surface,
        width: Int,
        height: Int,
        densityDpi: Int,
        waitForProbe: Boolean,
    ) {
        if (this.surface !== surface) {
            selectionWaitStarted.set(false)
            selectionWaitCompleted = false
        }
        this.surface = surface
        this.density = densityDpi
        val selection = selectedGpu()
        val maliFamily = DeviceGpuProbe.isMaliFamily() || selection?.source == "kbase"
        if (waitForProbe && !selectionWaitCompleted && maliFamily && selection?.isAuthoritativeArch != true) {
            state = X11State.ATTACHING
            Log.i(
                TAG,
                "GPU selection wait: source=${selection?.source ?: "missing"} " +
                    "authority=${selection?.authority ?: "missing"} arch=${selection?.arch ?: -1} " +
                    "reason=${selection?.reason ?: "missing"}",
            )
            scheduleSelectionWait(surface, width, height, densityDpi)
            return
        }
        hostPresentNewgen = shouldUseHostPresent(selection, maliFamily)
        /* HUSK_FIX: 旧驱动/高通仍以真实 Surface 尺寸为准。新版 Mali 的 host-present
         * 后端则保留会话启动时按设置计算出的桌面尺寸（native 环尺寸），SurfaceView
         * 只负责按系统规则缩放显示。*/
        if (!hostPresentNewgen && width > 0 && height > 0) {
            this.width = width
            this.height = height
        }
        Log.i(
            TAG,
            "GPU selection attach: hostPresentNewgen=$hostPresentNewgen " +
                "source=${selection?.source ?: "missing"} authority=${selection?.authority ?: "missing"} " +
                "arch=${selection?.arch ?: -1} reason=${selection?.reason ?: "missing"} " +
                "maliFamily=$maliFamily authoritative=${selection?.isAuthoritativeArch == true} " +
                "waitedForProbe=$waitForProbe",
        )
        state = X11State.ATTACHING
        if (attach(surface)) {
            // 视口按 prefs 计算后再套用：等价 LorieView 的 viewport
            // （拉伸铺满 / 等比居中留黑边）。
            applyViewport(width, height)
            state = X11State.RUNNING_ATTACHED
            clipboard.syncToGuest()
        } else {
            state = X11State.FAILED
            Log.e(TAG, "WD 上屏失败（SurfaceControl/缓冲分配不可用）")
        }
    }

    override fun resize(width: Int, height: Int, densityDpi: Int) {
        this.density = densityDpi
        /* HUSK_FIX: 转屏/改变尺寸后同样以视图尺寸为准，否则指针映射继续用旧尺寸。 */
        if (!hostPresentNewgen && width > 0 && height > 0) {
            this.width = width
            this.height = height
        }
        // 与 X11 同一规则（LorieView 的视口逻辑）：只改视口矩形，
        // 不拆层、不 detach——detach 那一刻会把 mutter 正连着的呈现抽走，转屏当场 139。
        val current = surface ?: return
        if (!current.isValid) return
        if (state == X11State.RUNNING_ATTACHED) applyViewport(width, height)
    }

    override fun detachSurface() {
        WdBridge.detach()
        surface = null
        selectionWaitStarted.set(false)
        selectionWaitCompleted = false
        state = X11State.RUNNING_HEADLESS
    }

    override fun stop() {
        started.set(false)
        selectionWaitStarted.set(false)
        selectionWaitCompleted = false
        clipboard.stopListening()
        WdBridge.setClipboardTarget(null)
        WdBridge.stop()
        surface = null
        state = X11State.STOPPED
    }

    // ---- 输入（真实映射：应用侧事件 → anland 输入通道 → mutter 虚拟输入设备）----

    /**
     * 应用回到前台时补一次「安卓 → 桌面」。Android 10+ 非前台应用读不到剪贴板，
     * 用户在外面复制完回到桌面，只有窗口重新拿到焦点时才能把它捞回来。
     */
    fun syncClipboardFromAndroid(reason: String) {
        if (!started.get() || !WdBridge.isConnected()) return
        clipboard.syncToGuest(reason)
    }

    /** 指针绝对定位，[x]/[y] 用桌面缓冲像素。 */
    fun pointerTo(x: Float, y: Float) = WdBridge.pointerMotion(x, y, 0f, 0f)

    /**
     * 指针移动：**绝对位置和相对位移都要给**。
     * mutter 侧调用的是 notify_absolute_relative_motion(x, y, dx, dy)，
     * 只给相对量、把 x/y 填 0，指针会被每次拽到左上角 (0,0)。
     */
    fun pointerMove(x: Float, y: Float, dx: Float, dy: Float) =
        WdBridge.pointerMotion(x, y, dx, dy)

    fun buttonPressed(pressed: Boolean) =
        WdBridge.pointerButton(WdBridge.Input.BTN_LEFT, pressed)

    /** 任意键：左 [WdBridge.Input.BTN_LEFT]、右 [WdBridge.Input.BTN_RIGHT]、中 [WdBridge.Input.BTN_MIDDLE]。 */
    fun button(button: Int, pressed: Boolean) = WdBridge.pointerButton(button, pressed)

    /** 键盘：直接投 anland 的 KEY 事件（[keycode] 是 Linux evdev 码）。 */
    fun keyEvdev(action: Int, keycode: Int) = WdBridge.key(action, keycode)

    fun scroll(vertical: Float) =
        WdBridge.pointerAxis(WdBridge.Input.AXIS_VERTICAL, vertical)

    /**
     * 滚轮：连续值 + 整格数。
     * [units] 10 ≈ 一格（clutter continuous scroll），[discrete] 给 Xwayland 用。
     * [axis] 用 [WdBridge.Input.AXIS_VERTICAL] / [WdBridge.Input.AXIS_HORIZONTAL]。
     * 后者对应 mutter 的 `handle_pointer_axis` axis 0/1。
     */
    fun scrollUnits(units: Float, discrete: Int, axis: Int = WdBridge.Input.AXIS_VERTICAL) =
        WdBridge.pointerAxis(axis, units, discrete)

    // ---- 指针位置 ----
    //
    // 位置必须**跨手势保持**：触摸板模式做的是相对位移，每次手势都从
    // 「当前指针在哪」累加。以前这份状态放在手势对象里，双指滚一下再抬起
    // 一根手指，剩下的那根就会把一个「不知道位置」的指针重新拽到屏幕中心，
    // 现场表现就是「鼠标上下乱闪」。

    @Volatile private var cursorX = Float.NaN
    @Volatile private var cursorY = Float.NaN
    @Volatile private var moveDiag = 0

    /** 已知的指针位置（桌面缓冲像素）；未知返回 null。 */
    fun cursor(): Pair<Float, Float>? =
        if (cursorX.isNaN() || cursorY.isNaN()) null else cursorX to cursorY

    fun moveCursorTo(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        pointerTo(x, y)
    }

    /** 相对移动并夹在 [width]×[height] 内；位置未知时先落到中心再累加。 */
    fun moveCursorBy(dx: Float, dy: Float, width: Float, height: Float) {
        val base = cursor() ?: (width / 2f to height / 2f)
        val rawX = base.first + dx
        val rawY = base.second + dy
        val nx = rawX.coerceIn(0f, width)
        val ny = rawY.coerceIn(0f, height)
        cursorX = nx
        cursorY = ny
        pointerMove(nx, ny, nx - base.first, ny - base.second)

        // 指针夹取诊断：被 bound 截断时必打，否则每 25 次打一次。
        // 用来区分「应用侧夹到一半」和「mutter 侧限制」，两边都不该夹。
        val n = ++moveDiag
        if (rawX != nx || rawY != ny || n % 25 == 0) {
            Log.i("HuskWDPtr", "ptr n=$n raw=(" + rawX.toInt() + "," + rawY.toInt() +
                ") -> (" + nx.toInt() + "," + ny.toInt() +
                ") bound=" + width.toInt() + "x" + height.toInt())
        }
    }

    fun touchDown(x: Float, y: Float, id: Int = 0) =
        WdBridge.touch(WdBridge.Input.ACTION_DOWN, x, y, id)

    fun touchMove(x: Float, y: Float, id: Int = 0) =
        WdBridge.touch(WdBridge.Input.ACTION_MOVE, x, y, id)

    fun touchUp(x: Float, y: Float, id: Int = 0) =
        WdBridge.touch(WdBridge.Input.ACTION_UP, x, y, id)

    /** 一批触摸点提交（anland TOUCH_FRAME），不发就是残缺批次。 */
    fun touchFrame() = WdBridge.touchFrame()

    fun status(): Status = Status(
        running = WdBridge.isRunning(),
        connected = WdBridge.isConnected(),
        frames = WdBridge.frameCount(),
        buffers = WdBridge.bufferCount(),
        width = width,
        height = height,
    )

    private fun attach(target: Surface): Boolean {
        if (!started.get()) return false
        if (!ensureListening()) return false
        /* 向系统申请这个刷新率：SurfaceFlinger 才会把显示切到 90/120Hz 去合成
         * 我们这层。只给 FIXED_SOURCE 的"来源帧率"，不强制切换显示模式。 */
        runCatching {
            /* 「不限」= 不写死来源帧率，让系统按内容自适应；其余情况按设置申请。 */
            if (refreshHz > 0) {
                target.setFrameRate(refreshHz.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }
        return WdBridge.attach(
            target,
            hostPresentNewgen = hostPresentNewgen,
            targetFps = refreshHz,
        )
    }
}
