package com.doro.terminal.shell.desktop

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.preference.PreferenceManager
import android.util.Log
import android.view.WindowManager
import com.doro.terminal.shell.R
import com.doro.terminal.shell.display.DesktopTransport
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.x11.X11RuntimeManager
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Owns only the local GNOME display session: start, observe, and stop. */
object LinuxHubDesktopSession {
    private const val TAG = "LinuxHubDesktop"

    data class Status(
        val running: Boolean,
        val pid: Long?,
        val display: String,
        val x11State: String,
        val captureReady: Boolean,
        val firstFrameReady: Boolean,
        val width: Int,
        val height: Int,
        val uptimeSeconds: Long,
        val lastError: String?,
        val stoppedByUser: Boolean,
        val outputTail: String,
    )

    private val lock = Any()
    private val logLock = Any()
    private val output = StringBuilder()
    @Volatile private var process: Process? = null
    @Volatile private var startedAt: Long = 0
    @Volatile private var lastError: String? = null
    @Volatile private var stoppedByUser = false
    @Volatile private var width: Int = 1280
    @Volatile private var height: Int = 1024
    @Volatile private var outputReader: Thread? = null
    private val starting = AtomicBoolean(false)

    private fun runtime(context: Context): DesktopTransport =
        X11RuntimeManager.get(context).transport

    fun start(
        context: Context,
        requestedWidth: Int? = null,
        requestedHeight: Int? = null,
    ): Status {
        val nativeSize = nativeDesktopSize(context)
        // Tablets report panels such as 3840x2512. Refusing that size made the
        // local desktop unlaunchable, so scale the requested desktop into the
        // supported range instead of rejecting the device.
        // 桌面尺寸规则与 X11 一致（LorieView.getDimensionsFromSettings）：
        // native = 视图尺寸（竖屏就出竖屏桌面）、scaled / exact / custom 按设置算，
        // adjustResolution 在方向相反时交换宽高。
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val (modeW, modeH) = com.doro.terminal.shell.wd.WdGeometry.desktopSize(
            prefs,
            requestedWidth ?: nativeSize.first,
            requestedHeight ?: nativeSize.second,
        )
        val (targetWidth, targetHeight) = DesktopSizePolicy.fit(modeW, modeH)
        synchronized(lock) {
            val manager = LinuxContainerManager(context)
            require(manager.isInitialized()) { tr(R.string.manager_error_not_initialized) }
            // 设置页的「软件渲染」开关已移除：桌面固定走硬件加速（Husk 自身的
            // GPU 能力探测与回退照旧，那是设备不支持时的兜底，不是用户选项）。
            val gpuAcceleration = true
            manager.ensureDesktopRuntimeAssets(gpuAcceleration)
            /* 键盘通道：绑定是系统状态，跟 APK 数据无关，重装就会丢。
             * 每次进桌面都幂等补一次，比只靠初始化更可靠。 */
            runCatching { com.doro.terminal.shell.wd.KeyInterceptor.launch(context) }
                .onFailure { Log.w(TAG, "键盘拦截绑定失败: ${it.message}") }
            DesktopSessionService.start(context)
            process?.takeIf { it.isAlive }?.let {
                val transport = runtime(context)
                if (transport.state.name == "RUNNING_ATTACHED") {
                    Log.i(TAG, "Desktop already running; keeping attached Surface size")
                } else {
                    width = targetWidth
                    height = targetHeight
                    transport.sendHeadlessWindowSize(width, height)
                }
                // WD：首帧要等 UI 把 Surface 挂上来（缓冲由宿主提供），这里不等。
                return status(context)
            }
            check(!starting.get()) { tr(R.string.manager_error_desktop_starting) }
            starting.set(true)
            try {
                width = targetWidth
                height = targetHeight
                val runtime = runtime(context)
                runtime.start()
                runtime.connectHeadless(width, height)
                // Boot GNOME against the headless renderer and prove a real
                // desktop frame before Android creates a SurfaceView. Creating
                // the visible surface first leaves OplusHecate waiting on a
                // buffer for the entire GNOME start and produces 3s warnings.
                val launched = manager.startDesktop(runtime.display, gpuAcceleration)
                process = launched
                startedAt = System.currentTimeMillis()
                lastError = null
                stoppedByUser = false
                synchronized(logLock) { output.clear() }
                attachOutputReader(context, launched)
                // 预热标记必须由真实桌面进程的存活状态落盘，不能依赖页面是否
                // 还在轮询 status()；用户启动后很快返回首页时，页面轮询会停掉。
                launchCacheWarmupWatch(context, launched)
                // WD 的帧只有在 UI 把 Surface 挂上来之后才会产生（生产者的缓冲
                // 由宿主提供），所以这里不等首帧。
                return status(context)
            } catch (failure: Throwable) {
                lastError = failure.message ?: failure.javaClass.simpleName
                Log.e(TAG, "Desktop start failed", failure)
                process?.let { managed ->
                    managed.destroy()
                    if (managed.isAlive) managed.destroyForcibly()
                }
                process = null
                startedAt = 0
                runCatching { manager.stopDesktopSession() }
                runCatching { manager.stopDesktopServices() }
                runCatching { DesktopSessionService.stop(context) }
                throw failure
            } finally {
                starting.set(false)
            }
        }
    }

    /** 桌面进程真实启动时间；用于公共通知和上岛的运行时长映射。 */
    fun startedAtMillis(): Long = startedAt

    /**
     * 桌面真实存活满 15 秒后落一次预热标记。独立于 Compose 页面轮询，
     * 这样启动桌面后马上返回首页也不会丢掉“需重开桌面”的提示。
     */
    private fun launchCacheWarmupWatch(context: Context, managed: Process) {
        Thread {
            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                if (!managed.isAlive) return@Thread
                runCatching { Thread.sleep(500L) }
            }
            if (!managed.isAlive) return@Thread
            runCatching {
                val warmup = LinuxContainerManager(context)
                if (warmup.cacheWarmupPending()) warmup.markCacheWarm()
            }
        }.apply {
            name = "linuxhub-cache-warmup"
            isDaemon = true
        }.start()
    }

    /** 桌面会话进程是否还活着（轻量判断，不触发状态整理）。 */
    fun isAlive(): Boolean = process?.isAlive == true

    fun status(context: Context): Status {
        val managed = process
        val alive = managed?.isAlive == true
        // 预热成功判据：这一轮桌面真的活满 15 秒（而不是"某个文件存在"——
        // 实测新容器里 ~/.local/share/applications 压根不会被创建）。
        // 落标记只影响"下一次"启动，所以这一轮用关缓存跑完不会被它打断。
        if (alive && startedAt > 0 && System.currentTimeMillis() - startedAt > 15_000L) {
            // 只有还没热的时候才建 manager，避免 status() 每 2 秒白建一次。
            runCatching {
                val warmup = LinuxContainerManager(context)
                if (warmup.cacheWarmupPending()) warmup.markCacheWarm()
            }
        }
        if (managed != null && !alive && startedAt > 0 && lastError == null) {
            val code = runCatching { managed.exitValue() }.getOrDefault(-1)
            val details = desktopFailureDetails(context)
            lastError = buildString {
                append(tr(R.string.manager_desktop_gnome_exited, code))
                if (details.isNotEmpty()) {
                    append('\n')
                    append(details.joinToString("\n"))
                }
            }
        }
        val now = System.currentTimeMillis()
        val transport = runtime(context)
        val x11State = transport.state.name
        val attachedSize = transport.attachedSize()
        return Status(
            running = alive,
            pid = null,
            display = transport.display,
            x11State = x11State,
            captureReady = x11State in setOf("RUNNING_HEADLESS", "RUNNING_ATTACHED"),
            firstFrameReady = transport.isDesktopFrameReady(),
            width = attachedSize?.first ?: width,
            height = attachedSize?.second ?: height,
            uptimeSeconds = if (alive && startedAt > 0) (now - startedAt) / 1000 else 0,
            lastError = lastError,
            stoppedByUser = stoppedByUser && !alive,
            outputTail = synchronized(logLock) { output.toString() },
        )
    }

    private fun desktopFailureDetails(context: Context): List<String> {
        val manager = LinuxContainerManager(context)
        fun tail(path: String, count: Int): List<String> = runCatching {
            val file = manager.resolveContainerFile(path, mustExist = false)
            if (!file.isFile) emptyList()
            else file.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .takeLast(count)
                .map { it.take(240) }
        }.getOrDefault(emptyList())

        val selection = tail("/tmp/doro-gpu-selection.log", 3)
        val probeError = tail("/tmp/doro-gpu-probe.log", 2)
        val shell = tail("/tmp/doro-gnome-shell.log", 4)
        return buildList {
            if (selection.isNotEmpty()) add("GPU: ${selection.joinToString(" | ")}")
            probeError.firstOrNull { it.startsWith("status=err") }?.let {
                add(tr(R.string.manager_desktop_probe_detail, it))
            }
            shell.forEach { add("GNOME: $it") }
        }
    }

    fun stop(context: Context): Status {
        synchronized(lock) {
            try {
                stopDesktopProcess(context)
                LinuxContainerManager(context).stopDesktopSession()
                LinuxContainerManager(context).stopDesktopServices()
                runtime(context).stop()
            } finally {
                DesktopSessionService.stop(context)
            }
        }
        return status(context)
    }

    /**
     * Stop the full desktop session when switching to a standalone guest app.
     *
     * The standalone page already mounted its SurfaceView and handed that
     * Surface to the singleton [com.doro.terminal.shell.wd.WdRuntime]. Calling
     * [stop] here would invoke WdRuntime.stop(), which clears that Surface and
     * stops the native display chain. Mutter then waits forever in Anland
     * setup for screen info/buffers and never creates wayland-0. Keep the
     * runtime and its Surface alive; GuestAppSession restarts the bridge and
     * reattaches the same Surface before starting its minimal compositor.
     */
    fun stopForGuest(context: Context): Status {
        synchronized(lock) {
            try {
                stopDesktopProcess(context)
                LinuxContainerManager(context).stopDesktopSession()
                LinuxContainerManager(context).stopDesktopServices()
                // Deliberately do not call runtime(context).stop(): the
                // SurfaceView belongs to the standalone page and must remain
                // available for WdRuntime.reattachLastSurface().
            } finally {
                DesktopSessionService.stop(context)
            }
        }
        return status(context)
    }

    private fun stopDesktopProcess(context: Context) {
        process?.let { managed ->
            managed.destroy()
            for (attempt in 0 until 20) {
                if (!managed.isAlive) break
                Thread.sleep(50)
            }
            if (managed.isAlive) managed.destroyForcibly()
        }
        process = null
        startedAt = 0
        stoppedByUser = true
    }

    private fun attachOutputReader(context: Context, managed: Process) {
        val logFile = File(context.filesDir, "linux/logs/desktop-session.log")
        logFile.parentFile?.mkdirs()
        if (logFile.length() > 512_000L) logFile.delete()
        outputReader = Thread {
            runCatching {
                managed.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        synchronized(logLock) {
                            output.appendLine(line)
                            if (output.length > 64_000) output.delete(0, output.length - 64_000)
                            runCatching { logFile.appendText("${System.currentTimeMillis()} $line\n") }
                        }
                    }
                }
            }
        }.apply {
            name = "linuxhub-desktop-output"
            isDaemon = true
            start()
        }
    }

    private fun nativeDesktopSize(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val physicalWidth: Int
        val physicalHeight: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 用**当前**窗口度量，不是 maximum：竖屏进入桌面时桌面就该是竖屏尺寸。
            // 以前固定成 max×min（永远横屏），竖屏下只能看到一半画面。
            val bounds = windowManager.currentWindowMetrics.bounds
            physicalWidth = bounds.width()
            physicalHeight = bounds.height()
        } else {
            val size = Point()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealSize(size)
            physicalWidth = size.x
            physicalHeight = size.y
        }
        check(physicalWidth > 0 && physicalHeight > 0) {
            tr(R.string.manager_error_desktop_size_unavailable)
        }
        return physicalWidth to physicalHeight
    }
}
