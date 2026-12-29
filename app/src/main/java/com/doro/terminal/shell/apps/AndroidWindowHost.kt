package com.doro.terminal.shell.apps

import android.content.ComponentName
import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Log
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.wd.WdRuntime
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host-side broker for Android apps rendered as separate GNOME windows.
 *
 * One abstract Unix socket is shared by all window clients. Each client sends
 * a JSON hello line, then receives binary frames (H.264 or JSON events) from
 * its own Shizuku helper and sends input/resize commands back. The helper runs
 * as shell uid and creates a public VirtualDisplay for exactly that client.
 */
internal object AndroidWindowHost {

    private const val TAG = "HuskAndroidWindow"
    private const val SOCKET_NAME = "com.linuxhub.myth.husk-android-window"
    private const val HELPER_ASSET = "husk/window/husk-window-host.dex"
    private const val HELPER_DIR = "/data/local/tmp"
    private const val HELPER_PREFIX = "com.linuxhub.myth-husk-window"
    private const val FRAME_VIDEO = 1
    private const val FRAME_EVENT = 2
    private const val MAX_FRAME_BYTES = 16 * 1024 * 1024
    private const val MAX_WINDOWS = 6
    private const val HELPER_MAIN = "com.linuxhub.husk.window.WindowHost"
    private const val HELPER_BITRATE = 6_000_000
    private const val DEFAULT_DPI = 160

    private val allowedCommands = setOf(
        "tap", "down", "move", "up", "scroll",
        "key", "keydown", "keyup", "text", "resize", "ping", "close",
    )

    private val running = AtomicBoolean(false)
    private val sessions = Collections.newSetFromMap(ConcurrentHashMap<Session, Boolean>())
    @Volatile private var serverThread: Thread? = null
    @Volatile private var server: LocalServerSocket? = null
    private val dexLock = Any()

    fun start(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val app = context.applicationContext
        serverThread = Thread({ serve(app) }, "husk-android-window-server").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { server?.close() }
        server = null
        sessions.toList().forEach { it.close() }
        sessions.clear()
        serverThread?.interrupt()
        serverThread = null
    }

    private fun serve(context: Context) {
        var listener: LocalServerSocket? = null
        try {
            listener = LocalServerSocket(SOCKET_NAME)
            server = listener
            Log.i(TAG, "listening $SOCKET_NAME")
            while (running.get()) {
                val client = try {
                    listener.accept()
                } catch (failure: Throwable) {
                    if (!running.get()) break
                    Log.w(TAG, "accept failed: ${failure.message}")
                    continue
                }
                if (sessions.size >= MAX_WINDOWS) {
                    sendErrorAndClose(client, tr(R.string.input_window_limit_reached, MAX_WINDOWS))
                    continue
                }
                val session = Session(context, client)
                sessions += session
                Thread({ session.run() }, "husk-android-window-session").apply {
                    isDaemon = true
                    start()
                }
            }
        } catch (failure: Throwable) {
            if (running.get()) Log.w(TAG, "server stopped: ${failure.message}")
        } finally {
            runCatching { listener?.close() }
            if (server === listener) server = null
        }
    }

    private fun sendErrorAndClose(client: LocalSocket, message: String) {
        runCatching {
            val payload = JSONObject()
                .put("event", "error")
                .put("message", message)
                .toString()
                .toByteArray(StandardCharsets.UTF_8)
            val out = DataOutputStream(client.outputStream)
            out.writeInt(payload.size)
            out.writeInt(FRAME_EVENT)
            out.write(payload)
            out.flush()
        }
        runCatching { client.close() }
    }

    /**
     * 把窗口 helper 放到 shell（uid 2000）一定能读的位置，返回它的路径。
     *
     * 不能放 /storage/emulated/0/Android/data/<pkg>/...：Android 11+ 的 FUSE
     * 按调用者 uid 判权限，部分 ROM（如 HyperOS 3）直接拒绝 shell 进入
     * Android/data，app_process 读不到 dex → 找不到 WindowHost → SIGABRT。
     * 改为经 Shizuku 的 stdin 管道把 dex 字节交给 shell，由 shell 原子写入
     * /data/local/tmp（shell 自己的目录，只要 Shizuku 能跑就一定可读），
     * 不依赖外部存储策略。文件名带 dex 哈希，内容变了自然换新文件。
     */
    private fun prepareHelperDex(context: Context): String {
        val bytes = context.assets.open(HELPER_ASSET).use { it.readBytes() }
        val tag = MessageDigest.getInstance("SHA-256").digest(bytes)
            .take(6).joinToString("") { "%02x".format(it) }
        val path = "$HELPER_DIR/$HELPER_PREFIX-$tag.dex"
        synchronized(dexLock) {
            val quoted = shellQuote(path)
            val write = "cat > $quoted.tmp.\$\$ && chmod 644 $quoted.tmp.\$\$ && mv -f $quoted.tmp.\$\$ $quoted"
            if (!ShizukuBridge.writeShellFile(write, bytes)) {
                error(tr(R.string.input_window_helper_write_failed, path))
            }
            val check = ShizukuBridge.shell("test -r $quoted && test -s $quoted && echo HUSK_READY")
            if (check?.trim() != "HUSK_READY") {
                error(tr(R.string.input_window_helper_unreadable, path))
            }
        }
        return path
    }

    private fun appLabel(context: Context, component: String): String {
        val packageName = ComponentName.unflattenFromString(component)?.packageName
            ?: return component
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().trim()
        }.getOrNull()?.ifBlank { packageName } ?: packageName
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun stateMessage(state: ShizukuBridge.State): String = when (state) {
        ShizukuBridge.State.NOT_INSTALLED -> tr(R.string.input_shizuku_not_installed)
        ShizukuBridge.State.NOT_RUNNING -> tr(R.string.input_shizuku_not_running)
        ShizukuBridge.State.NO_PERMISSION -> tr(R.string.input_shizuku_no_permission)
        ShizukuBridge.State.READY -> tr(R.string.input_shizuku_ready)
    }

    private class Session(
        private val context: Context,
        private val socket: LocalSocket,
    ) {
        private val closed = AtomicBoolean(false)
        @Volatile private var process: Process? = null
        @Volatile private var helperInput: OutputStream? = null
        @Volatile private var guestOutput: DataOutputStream? = null
        private val outputLock = Any()
        private val stdinLock = Any()
        private val stderrTail = ArrayDeque<String>()
        private val stderrLock = Any()
        @Volatile private var forwardedFrames = 0

        fun run() {
            try {
                socket.soTimeout = 15_000
                val guestInput = BufferedReader(
                    InputStreamReader(socket.inputStream, StandardCharsets.UTF_8),
                )
                val hello = guestInput.readLine()
                    ?: error(tr(R.string.input_window_missing_hello))
                socket.soTimeout = 0
                guestOutput = DataOutputStream(socket.outputStream)
                val request = JSONObject(hello)
                val component = request.optString("component").trim()
                if (!component.contains("/")) {
                    sendError(tr(R.string.input_window_invalid_component, component))
                    return
                }
                val width = request.optInt("width", 720).coerceIn(240, 1920)
                val height = request.optInt("height", 960).coerceIn(240, 1920)
                val dpi = request.optInt("dpi", DEFAULT_DPI).coerceIn(120, 640)

                sendEvent(
                    JSONObject()
                        .put("event", "hello")
                        .put("component", component)
                        .put("title", appLabel(context, component)),
                )

                val state = ShizukuBridge.state(context)
                if (state != ShizukuBridge.State.READY) {
                    sendError(tr(R.string.input_window_shizuku_required, stateMessage(state)))
                    return
                }

                val dexPath = prepareHelperDex(context)
                val fps = WdRuntime.refreshHzOf(context).let {
                    if (it <= 0) 60 else it.coerceIn(15, 60)
                }
                val command = "CLASSPATH=${shellQuote(dexPath)} " +
                    "exec app_process /system/bin $HELPER_MAIN " +
                    "$width $height $dpi ${shellQuote(component)} $fps $HELPER_BITRATE"
                Log.i(TAG, "start $component ${width}x$height dpi=$dpi fps=$fps dex=$dexPath")
                val helper = ShizukuBridge.openProcess(command)
                if (helper == null) {
                    sendError(tr(R.string.input_window_shizuku_start_failed))
                    return
                }
                process = helper
                helperInput = helper.outputStream
                startStderrReader(helper)
                startHelperForwarder(helper)

                while (!closed.get()) {
                    val line = guestInput.readLine() ?: break
                    if (line.isBlank()) continue
                    if (line.length > 64 * 1024) {
                        sendError(tr(R.string.input_window_command_too_long))
                        break
                    }
                    val commandName = line.trim().substringBefore(' ')
                    if (commandName !in allowedCommands) {
                        Log.w(TAG, "drop unsupported command: $commandName")
                        continue
                    }
                    val input = helperInput
                    if (input != null) {
                        synchronized(stdinLock) {
                            input.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
                            input.flush()
                        }
                    }
                    if (commandName == "close") break
                }
            } catch (failure: Throwable) {
                if (!closed.get()) {
                    Log.w(TAG, "session failed: ${failure.message}")
                    sendError(tr(R.string.input_window_connection_failed, failure.message ?: failure.javaClass.simpleName))
                }
            } finally {
                close()
                sessions.remove(this)
            }
        }

        private fun startStderrReader(helper: Process) {
            Thread({
                runCatching {
                    helper.errorStream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                        lines.forEach { line ->
                            Log.i(TAG, "helper: $line")
                            synchronized(stderrLock) {
                                if (stderrTail.size >= 8) stderrTail.removeFirst()
                                stderrTail.addLast(line)
                            }
                        }
                    }
                }
            }, "husk-android-window-stderr").apply {
                isDaemon = true
                start()
            }
        }

        private fun startHelperForwarder(helper: Process) {
            Thread({
                val input = DataInputStream(BufferedInputStream(helper.inputStream, 128 * 1024))
                try {
                    while (!closed.get()) {
                        val length = input.readInt()
                        val type = input.readInt()
                        if (length < 0 || length > MAX_FRAME_BYTES) {
                            error(tr(R.string.input_window_invalid_frame_length, length))
                        }
                        val payload = ByteArray(length)
                        if (length > 0) input.readFully(payload)
                        if (type == FRAME_VIDEO) forwardedFrames++
                        writeGuestFrame(type, payload)
                    }
                } catch (eof: EOFException) {
                    if (!closed.get()) {
                        if (forwardedFrames == 0) {
                            val tail = synchronized(stderrLock) { stderrTail.joinToString(" | ") }
                            sendError(
                                if (tail.isBlank()) tr(R.string.input_window_process_exited)
                                else tr(R.string.input_window_start_failed, tail),
                            )
                        }
                    }
                } catch (failure: Throwable) {
                    if (!closed.get()) {
                        Log.w(TAG, "helper stream ended: ${failure.message}")
                        sendError(tr(R.string.input_window_video_stream_interrupted, failure.message ?: failure.javaClass.simpleName))
                    }
                } finally {
                    if (!closed.get()) {
                        runCatching { socket.close() }
                    }
                }
            }, "husk-android-window-forwarder").apply {
                isDaemon = true
                start()
            }
        }

        private fun writeGuestFrame(type: Int, payload: ByteArray) {
            val out = guestOutput ?: return
            synchronized(outputLock) {
                out.writeInt(payload.size)
                out.writeInt(type)
                out.write(payload)
                out.flush()
            }
        }

        private fun sendEvent(json: JSONObject) {
            writeGuestFrame(
                FRAME_EVENT,
                json.toString().toByteArray(StandardCharsets.UTF_8),
            )
        }

        private fun sendError(message: String) {
            if (closed.get()) return
            runCatching {
                sendEvent(
                    JSONObject()
                        .put("event", "error")
                        .put("message", message),
                )
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching {
                val input = helperInput
                if (input != null) {
                    synchronized(stdinLock) {
                        input.write("close\n".toByteArray(StandardCharsets.UTF_8))
                        input.flush()
                    }
                }
            }
            runCatching { helperInput?.close() }
            helperInput = null
            val helper = process
            process = null
            if (helper != null) {
                runCatching { helper.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                runCatching { helper.destroy() }
            }
            runCatching { socket.close() }
        }
    }
}
