package com.doro.terminal.shell.apps

import android.content.Context
import android.util.Log
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.wd.WdRuntime
import java.io.File

/**
 * 独立应用模式（GuestAppSession）—— 一个 Android 任务一个独立会话。
 *
 * 每个任务持有自己的 WdRuntime、native sessionId、socket、XDG_RUNTIME_DIR、
 * 私有 session bus 和最小 Mutter；多个应用可以同时存在，互不抢占、互不停止。
 * 完整桌面仍固定使用 sessionId=0 / /run/husk/display.sock，完全不受影响。
 */
internal object GuestAppSession {
    private const val TAG = "GuestAppSession"

    data class Target(
        val desktopId: String,
        val name: String,
        val exec: String,
    )

    data class Status(
        val running: Boolean,
        val pid: Long?,
        val target: Target?,
        val display: String,
        val compositorReady: Boolean,
        val firstFrameReady: Boolean,
        val width: Int,
        val height: Int,
        val uptimeSeconds: Long,
        val lastError: String?,
        val outputTail: String,
    )

    private class TaskSession(
        val taskId: Int,
        val sessionId: Long,
        val sessionKey: String,
        val runtime: WdRuntime,
        val socketPath: String,
        val runtimeDir: String,
        var process: Process? = null,
        var target: Target? = null,
        var startedAt: Long = 0L,
        var compositorReady: Boolean = false,
        var maximizedSent: Boolean = false,
        var stoppedByUser: Boolean = false,
        var stopping: Boolean = false,
        var generation: Long = 0L,
        var lastError: String? = null,
        var lastErrorTaskId: Int = 0,
        val output: StringBuilder = StringBuilder(),
        var outputReader: Thread? = null,
        /** 同一 Android 任务的启动/恢复只允许一条路径进入 WD 和 Mutter。 */
        val startLock: Any = Any(),
    )

    private val lock = Any()
    private val logLock = Any()
    private val sessions = LinkedHashMap<Int, TaskSession>()

    /** 兼容诊断入口：没有 Android task 时固定用 0 号任务。 */
    private const val LEGACY_TASK_ID = 0

    fun targetOf(entry: GuestGuiApps.Entry): Target? {
        val exec = entry.exec.trim()
        if (exec.isEmpty()) return null
        return Target(
            desktopId = entry.source.removeSuffix(".desktop"),
            name = entry.name,
            exec = exec,
        )
    }

    fun start(
        context: Context,
        target: Target,
        requestedWidth: Int = 0,
        requestedHeight: Int = 0,
    ): Status = start(context, LEGACY_TASK_ID, target, requestedWidth, requestedHeight)

    fun start(
        context: Context,
        requested: List<Target>,
        requestedWidth: Int = 0,
        requestedHeight: Int = 0,
    ): Status = start(context, LEGACY_TASK_ID, requested, requestedWidth, requestedHeight)

    fun start(
        context: Context,
        taskId: Int,
        target: Target,
        requestedWidth: Int = 0,
        requestedHeight: Int = 0,
    ): Status = start(context, taskId, listOf(target), requestedWidth, requestedHeight)

    private fun start(
        context: Context,
        taskId: Int,
        requested: List<Target>,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Status {
        val clean = requested.distinctBy { it.desktopId }
        require(clean.size == 1) { tr(R.string.apps_single_app_task_limit) }
        val appContext = context.applicationContext
        val manager = LinuxContainerManager(appContext)
        require(manager.isInitialized()) { tr(R.string.apps_ubuntu_not_initialized) }

        val target = clean.first()
        val task = synchronized(lock) {
            val existing = sessions[taskId]
            if (existing != null && existing.process?.isAlive == true &&
                existing.target?.desktopId == target.desktopId
            ) {
                return status(appContext, taskId)
            }
            if (existing != null) {
                // Reuse the TaskSession and its WdRuntime/socket. The Activity
                // already holds this exact runtime object; replacing it here
                // leaves the Surface attached to a different native session.
                stopTaskLocked(appContext, taskId, releaseRuntime = false)
                clearPidFiles(appContext, existing)
                existing.target = target
                existing
            } else {
                val nativeSessionId = if (taskId > 0) taskId.toLong() else nextLegacySessionId()
                val sessionKey = "guest-$taskId"
                val runtime = WdRuntime(appContext, sessionKey, nativeSessionId)
                val runtimeDir = "/tmp/runtime-${AndroidAppsToDesktop.username(appContext) ?: "user"}-$sessionKey"
                TaskSession(
                    taskId = taskId,
                    sessionId = nativeSessionId,
                    sessionKey = sessionKey,
                    runtime = runtime,
                    socketPath = runtime.socketPath,
                    runtimeDir = runtimeDir,
                    target = target,
                ).also { sessions[taskId] = it }
            }
        }

        try {
            synchronized(task.startLock) {
                // 启动/恢复可能是 LaunchedEffect、onResume 和页面重试同时触发。
                // 这里必须让同一任务串行：否则第二条路径会 stop 掉刚建好的
                // 本任务 WD 监听，Mutter 随后连接一个已经消失的 socket。
                if (task.process?.isAlive == true && task.target?.desktopId == target.desktopId) {
                    return status(appContext, taskId)
                }
                val actualSize = actualDisplaySize(appContext, task.runtime, requestedWidth, requestedHeight)
                task.runtime.start()
                task.runtime.connectHeadless(actualSize.first, actualSize.second)
                check(task.runtime.restartForGuestSession()) { tr(R.string.apps_wd_transport_not_listening) }

                val launched = manager.startGuestAppSession(
                    display = task.runtime.display,
                    targets = clean,
                    sessionId = task.sessionKey,
                    socketPath = task.runtime.guestSocketPath,
                    runtimeDir = task.runtimeDir,
                )
                synchronized(lock) {
                    task.process = launched
                    task.startedAt = System.currentTimeMillis()
                    task.lastError = null
                    task.lastErrorTaskId = 0
                    task.stoppedByUser = false
                    task.compositorReady = false
                    task.maximizedSent = false
                    task.generation += 1
                    synchronized(logLock) { task.output.clear() }
                    attachOutputReader(appContext, task, launched, task.generation)
                }
                Log.i(TAG, "started task=$taskId session=${task.sessionId} target=${clean.first().desktopId} pid=$launched socket=${task.socketPath} runtimeDir=${task.runtimeDir}")
                return status(appContext, taskId)
            }
        } catch (failure: Throwable) {
            synchronized(lock) {
                task.lastError = failure.message ?: failure.javaClass.simpleName
                task.lastErrorTaskId = taskId
            }
            Log.e(TAG, "start failed task=$taskId", failure)
            stopTask(appContext, taskId)
            throw failure
        }
    }

    private var legacySessionSeq = 1000L
    private fun nextLegacySessionId(): Long = ++legacySessionSeq

    /** 返回该任务自己的 WD 运行时；主桌面不会使用这里的对象。 */
    /** 只读取已存在的会话运行时；不会顺手创建新会话（用于窗口焦点回捞剪贴板）。 */
    fun runtimeIfExists(taskId: Int): WdRuntime? = synchronized(lock) { sessions[taskId]?.runtime }

    fun runtimeFor(context: Context, taskId: Int): WdRuntime {
        synchronized(lock) {
            sessions[taskId]?.let { return it.runtime }
            val nativeSessionId = if (taskId > 0) taskId.toLong() else nextLegacySessionId()
            val key = "guest-$taskId"
            val runtime = WdRuntime(context.applicationContext, key, nativeSessionId)
            val runtimeDir = "/tmp/runtime-${AndroidAppsToDesktop.username(context) ?: "user"}-$key"
            sessions[taskId] = TaskSession(
                taskId = taskId,
                sessionId = nativeSessionId,
                sessionKey = key,
                runtime = runtime,
                socketPath = runtime.socketPath,
                runtimeDir = runtimeDir,
            )
            return runtime
        }
    }

    fun prepareRuntime(context: Context): Boolean = prepareRuntime(context, 0, 0)
    fun prepareRuntime(context: Context, requestedWidth: Int, requestedHeight: Int): Boolean =
        prepareRuntime(context, LEGACY_TASK_ID, requestedWidth, requestedHeight)

    fun prepareRuntime(context: Context, taskId: Int, requestedWidth: Int, requestedHeight: Int): Boolean {
        val task = synchronized(lock) { sessions[taskId] } ?: return false
        task.runtime.start()
        val size = actualDisplaySize(context, task.runtime, requestedWidth, requestedHeight)
        task.runtime.connectHeadless(size.first, size.second)
        val ready = task.runtime.restartForGuestSession()
        Log.i(TAG, "prepareRuntime task=$taskId ready=$ready state=${task.runtime.state}")
        return ready && task.runtime.status().running
    }

    fun activateTask(context: Context, taskId: Int, sources: List<String>) {
        val clean = sources.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty() || clean.size > 1) return
        val appContext = context.applicationContext
        val existing = synchronized(lock) { sessions[taskId] }
        if (existing?.process?.isAlive == true &&
            existing.target?.desktopId == clean.first().removeSuffix(".desktop")
        ) return
        Thread({
            runCatching {
                val all = GuestGuiApps.list(appContext)
                val found = clean.mapNotNull { source ->
                    all.firstOrNull { it.source == source || it.source.removeSuffix(".desktop") == source }
                }
                val target = found.firstOrNull()?.let { targetOf(it) } ?: return@Thread
                start(appContext, taskId, target)
            }.onFailure { Log.e(TAG, "activateTask failed task=$taskId", it) }
        }, "linuxhub-guest-activate-$taskId").apply {
            isDaemon = true
            start()
        }
    }

    fun status(context: Context): Status = status(context, LEGACY_TASK_ID)

    fun status(context: Context, taskId: Int): Status {
        val task = synchronized(lock) { sessions[taskId] }
        val managed = task?.process
        val alive = managed?.isAlive == true
        if (task != null && managed != null && !alive && task.startedAt > 0 && task.lastError == null &&
            !task.stoppedByUser && !task.stopping
        ) {
            val code = runCatching { managed.exitValue() }.getOrDefault(-1)
            val details = synchronized(logLock) {
                task.output.toString().lineSequence().filter { it.isNotBlank() }.toList().takeLast(6)
            }
            task.lastError = buildString {
                append(tr(R.string.apps_session_exited, code))
                if (details.isNotEmpty()) append("\n").append(details.joinToString("\n"))
            }
            task.lastErrorTaskId = taskId
        }
        val runtimeStatus = task?.runtime?.status()
        val ready = task != null && alive && task.runtime.isDesktopFrameReady()
        val metrics = context.resources.displayMetrics
        val liveWidth = runtimeStatus?.width?.takeIf { it > 0 } ?: metrics.widthPixels
        val liveHeight = runtimeStatus?.height?.takeIf { it > 0 } ?: metrics.heightPixels
        val now = System.currentTimeMillis()
        return Status(
            running = task != null && alive,
            pid = if (task != null && alive) appPid(context, task) ?: sessionPid(context, task) else null,
            target = task?.target,
            display = task?.runtime?.display ?: "wayland-0",
            compositorReady = task?.compositorReady == true,
            firstFrameReady = ready,
            width = liveWidth,
            height = liveHeight,
            uptimeSeconds = if (task != null && alive && task.startedAt > 0) (now - task.startedAt) / 1000 else 0,
            lastError = task?.lastError,
            outputTail = task?.let { synchronized(logLock) { it.output.toString() } }.orEmpty(),
        )
    }

    fun stopTask(context: Context, taskId: Int): Boolean {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (!sessions.containsKey(taskId)) return true
            stopTaskLocked(appContext, taskId, releaseRuntime = true)
        }
        return true
    }

    private fun stopTaskLocked(context: Context, taskId: Int, releaseRuntime: Boolean) {
        val task = sessions[taskId] ?: return
        task.stopping = true
        try {
            task.generation += 1
            task.process?.let { managed ->
                managed.destroy()
                for (attempt in 0 until 20) {
                    if (!managed.isAlive) break
                    Thread.sleep(50)
                }
                if (managed.isAlive) managed.destroyForcibly()
            }
            task.process = null
            task.startedAt = 0
            task.compositorReady = false
            runCatching { AndroidBridgeServer.stop() }
            task.maximizedSent = false
            task.stoppedByUser = true
            runCatching { LinuxContainerManager(context).killStaleGuestProcesses(onlySessionId = task.sessionKey) }
            runCatching { LinuxContainerManager(context).stopGuestAudio(task.runtimeDir) }
            clearPidFiles(context, task)
            if (releaseRuntime) {
                runCatching { task.runtime.stop() }
                // Native stop unlinks only a live session's socket_path; a session
                // that died before listen left a stale file behind. Remove the
                // task-owned socket explicitly so /run/husk never accumulates ghosts.
                runCatching { File(task.socketPath).delete() }
            }
        } finally {
            task.stopping = false
            if (releaseRuntime) sessions.remove(taskId)
        }
    }

    fun stopForBackground(context: Context) {
        val ids = synchronized(lock) { sessions.keys.toList() }
        if (ids.isEmpty()) return
        val appContext = context.applicationContext
        Thread({
            synchronized(lock) {
                ids.forEach { id -> stopTaskLocked(appContext, id, releaseRuntime = false) }
            }
        }, "linuxhub-guest-stop-all").apply { isDaemon = true; start() }
    }

    fun stopIfNoGuestTasks(context: Context) {
        val appContext = context.applicationContext
        val hasGuestTask = runCatching {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.appTasks.any { task ->
                task.taskInfo?.baseIntent?.component?.className == "com.java.myapplication.GuestAppActivity"
            }
        }.getOrDefault(true)
        if (hasGuestTask) return
        val ids = synchronized(lock) { sessions.keys.toList() }
        Thread({
            ids.forEach { id -> runCatching { stopTask(appContext, id) } }
        }, "linuxhub-guest-stop-orphans").apply { isDaemon = true; start() }
    }

    fun stopWhenLastGuestTask(context: Context, finishingTaskId: Int) {
        // 只停自己这个任务，不碰其它独立应用任务。
        runCatching { stopTask(context, finishingTaskId) }
    }

    fun isActive(): Boolean = synchronized(lock) { sessions.values.any { it.process?.isAlive == true } }

    fun activeTask(): Int = synchronized(lock) {
        sessions.values.firstOrNull { it.process?.isAlive == true }?.taskId ?: 0
    }

    fun stop(context: Context): Status {
        val appContext = context.applicationContext
        val ids = synchronized(lock) { sessions.keys.toList() }
        ids.forEach { stopTask(appContext, it) }
        return status(appContext)
    }

    private fun actualDisplaySize(
        context: Context,
        runtime: WdRuntime?,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Pair<Int, Int> {
        if (requestedWidth > 0 && requestedHeight > 0) return requestedWidth to requestedHeight
        val attached = runtime?.attachedSize()
        if (attached != null && attached.first > 0 && attached.second > 0) return attached
        val status = runtime?.status()
        if (status != null && status.width > 0 && status.height > 0) return status.width to status.height
        val metrics = context.resources.displayMetrics
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun runtimeDirFile(context: Context, task: TaskSession, name: String): File? = runCatching {
        val paths = ContainerPaths(context)
        File(paths.rootfsDir, task.runtimeDir.removePrefix("/") + "/" + name)
    }.getOrNull()

    private fun readPidFile(context: Context, task: TaskSession, name: String): Long? = runCatching {
        runtimeDirFile(context, task, name)?.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
    }.getOrNull()

    private fun appPid(context: Context, task: TaskSession): Long? =
        readPidFile(context, task, "linuxhub-guest-app.pid")

    private fun sessionPid(context: Context, task: TaskSession): Long? =
        readPidFile(context, task, "linuxhub-guest-session.pid")

    private fun clearPidFiles(context: Context, task: TaskSession) {
        runCatching {
            runtimeDirFile(context, task, "linuxhub-guest-app.pid")?.delete()
            runtimeDirFile(context, task, "linuxhub-guest-session.pid")?.delete()
        }
    }

    private fun maybeMaximizeWhenMapped(context: Context, task: TaskSession, generation: Long) {
        if (task.maximizedSent) return
        Thread {
            val deadline = System.nanoTime() + 12_000_000_000L
            while (System.nanoTime() < deadline && generation == task.generation && task.process?.isAlive == true) {
                if (task.runtime.isDesktopFrameReady()) {
                    val claimed = synchronized(lock) {
                        if (task.maximizedSent) false else {
                            task.maximizedSent = true
                            true
                        }
                    }
                    if (!claimed) return@Thread
                    val down = com.doro.terminal.shell.wd.WdBridge.Input.ACTION_DOWN
                    val up = com.doro.terminal.shell.wd.WdBridge.Input.ACTION_UP
                    task.runtime.keyEvdev(down, com.doro.terminal.shell.wd.DesktopKeys.EVDEV_SUPER_LEFT)
                    task.runtime.keyEvdev(down, com.doro.terminal.shell.wd.DesktopKeys.EVDEV_KEY_M)
                    task.runtime.keyEvdev(up, com.doro.terminal.shell.wd.DesktopKeys.EVDEV_KEY_M)
                    task.runtime.keyEvdev(up, com.doro.terminal.shell.wd.DesktopKeys.EVDEV_SUPER_LEFT)
                    Log.i(TAG, "maximize sent task=${task.taskId} generation=$generation")
                    return@Thread
                }
                Thread.sleep(100)
            }
        }.apply {
            name = "linuxhub-guest-maximize-${task.taskId}"
            isDaemon = true
            start()
        }
    }

    private fun attachOutputReader(context: Context, task: TaskSession, managed: Process, generation: Long) {
        val logFile = File(context.filesDir, "linux/logs/guest-app-session-${task.taskId}.log")
        logFile.parentFile?.mkdirs()
        if (logFile.length() > 512_000L) logFile.delete()
        task.outputReader = Thread {
            runCatching {
                managed.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (generation != task.generation) return@forEach
                        synchronized(logLock) {
                            task.output.appendLine(line)
                            if (task.output.length > 64_000) task.output.delete(0, task.output.length - 64_000)
                            runCatching { logFile.appendText("${System.currentTimeMillis()} $line\n") }
                        }
                        if (line.contains("stage=") || line.contains("guest-app-exit") ||
                            line.contains("mutter") || line.contains("Gdk-") ||
                            line.contains("GLib-") || line.contains("ERROR") ||
                            line.contains("Failed") || line.contains("failed")
                        ) {
                            Log.i(TAG, "guest-out task=${task.taskId}: $line")
                        }
                        if (line.contains("stage=guest-app-ready")) task.compositorReady = true
                        if (line.contains("stage=guest-app-started")) {
                            maybeMaximizeWhenMapped(context, task, generation)
                        }
                    }
                }
            }
        }.apply {
            name = "linuxhub-guest-output-${task.taskId}"
            isDaemon = true
            start()
        }
    }
}
