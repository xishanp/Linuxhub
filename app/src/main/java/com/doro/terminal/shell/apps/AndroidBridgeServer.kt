package com.doro.terminal.shell.apps

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 实验室 · 安卓直通 的宿主端桥。
 *
 * 只在「独立应用窗口」里被勾选的应用会话存活期间运行：监听一个 Linux 抽象
 * 命名空间 socket（`\0linuxhub-android-bridge`），guest 侧连上来以后用 Shizuku
 * 起一个 `/system/bin/sh`，把 stdin/stdout/stderr 原样对拷过去。
 *
 * GNOME 桌面会话完全不知道这个名字，也拿不到任何环境变量 —— 不受影响。
 */
internal object AndroidBridgeServer {
    private const val TAG = "HuskAndroidBridge"
    const val SOCKET_NAME = "linuxhub-android-bridge"

    private val running = AtomicBoolean(false)
    @Volatile private var server: LocalServerSocket? = null
    @Volatile private var appContext: Context? = null

    @Synchronized
    fun start(context: Context): Boolean {
        appContext = context.applicationContext
        if (running.get() && server != null) return true
        val bound = runCatching { LocalServerSocket(SOCKET_NAME) }.getOrNull() ?: run {
            Log.w(TAG, "bind failed: $SOCKET_NAME")
            return false
        }
        server = bound
        running.set(true)
        Thread({ acceptLoop(bound) }, "linuxhub-android-bridge-accept").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "listening $SOCKET_NAME")
        return true
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(s: LocalServerSocket) {
        while (running.get()) {
            val client = runCatching { s.accept() }.getOrNull() ?: break
            Thread({ handle(client) }, "linuxhub-android-bridge-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(client: LocalSocket) {
        try {
            val input = client.inputStream
            val output = client.outputStream
            val first = readLine(input) ?: return
            if (first != "shell") return
            val ctx = appContext
            if (ctx == null) {
                output.write("android bridge: host context unavailable\n".toByteArray())
                output.flush()
                return
            }
            val proc = AndroidBridgeAuth.openShell(ctx, "exec /system/bin/sh -i") ?: run {
                output.write("android bridge: root / Shizuku shell unavailable\n".toByteArray())
                output.flush()
                return
            }
            relay(proc, input, output)
        } catch (t: Throwable) {
            Log.w(TAG, "conn error: ${t.message}")
        } finally {
            runCatching { client.close() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            if (sb.length < 256) sb.append(b.toChar())
        }
    }

    private fun relay(proc: Process, clientIn: InputStream, clientOut: OutputStream) {
        fun pump(stream: InputStream) {
            Thread({
                val buf = ByteArray(8192)
                try {
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        synchronized(clientOut) {
                            clientOut.write(buf, 0, n)
                            clientOut.flush()
                        }
                    }
                } catch (_: Throwable) {
                }
            }, "linuxhub-android-bridge-pump").apply { isDaemon = true; start() }
        }
        pump(proc.inputStream)
        pump(proc.errorStream)
        try {
            val buf = ByteArray(8192)
            while (true) {
                val n = clientIn.read(buf)
                if (n < 0) break
                proc.outputStream.write(buf, 0, n)
                proc.outputStream.flush()
            }
        } catch (_: Throwable) {
        }
        runCatching { proc.outputStream.close() }
        runCatching { proc.destroy() }
    }
}
