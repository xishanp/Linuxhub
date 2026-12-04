package com.doro.terminal.shell.apps

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 桌面图标 → 真安卓应用的那一跳。
 *
 * guest 侧 `/usr/local/bin/husk-android-launch` 只做一件事：把 `pkg/cls`
 * 原子写进 `~/.local/share/husk-android/requests/` 下的 .req。这里把落盘的请求
 * 捡起来，用宿主身份起 Activity —— 走的是系统自己的进程和窗口，不经过任何
 * 编码/转发路径，所以点开就是原生应用，延迟就是系统本身。
 *
 * 只在桌面会话存活期间跑（[com.doro.terminal.shell.desktop.DesktopSessionService]）。
 */
internal object AndroidAppLaunchRelay {

    private const val TAG = "HuskAndroidRelay"
    private const val INTERVAL_MS = 150L
    /** 抽屉重扫周期：装了/卸了应用，不重启桌面也能跟上。 */
    private const val RESYNC_MS = 20_000L
    @Volatile private var lastSyncAt = 0L

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false

    fun start(context: Context) {
        if (running) return
        val app = context.applicationContext
        running = true
        thread = Thread({ loop(app) }, "husk-android-relay").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun loop(context: Context) {
        sync(context)
        lastSyncAt = System.currentTimeMillis()
        while (running) {
            if (System.currentTimeMillis() - lastSyncAt >= RESYNC_MS) {
                sync(context)
                lastSyncAt = System.currentTimeMillis()
            }
            try {
                drain(context)
            } catch (failure: Throwable) {
                Log.w(TAG, "处理启动请求失败：${failure.message}")
            }
            try {
                Thread.sleep(INTERVAL_MS)
            } catch (interrupted: InterruptedException) {
                return
            }
        }
    }

    private fun sync(context: Context) {
        runCatching {
            val result = AndroidAppsToDesktop.sync(context)
            if (result.changed) {
                Log.i(TAG, "抽屉同步：${result.count} 个 → ${result.location}")
            } else if (result.error != null) {
                Log.w(TAG, "抽屉同步跳过：" + result.error)
            }
        }
    }

    private fun drain(context: Context) {
        val dir: File = AndroidAppsToDesktop.requestsDir(context) ?: return
        val pending = dir.listFiles { file -> file.isFile && file.name.endsWith(".req") } ?: return
        if (pending.isEmpty()) return
        for (file in pending.sortedBy { it.name }) {
            val flattened = runCatching { file.readText().trim() }.getOrNull().orEmpty()
            val (launched, why) = if (flattened.isEmpty()) {
                false to "请求文件是空的"
            } else if (ShizukuBridge.freeformEnabled(context) &&
                ShizukuBridge.state(context) == ShizukuBridge.State.READY
            ) {
                /* 开了自由窗口 + Shizuku 可用：按窗口起，浮在桌面之上，可拖可缩放，
                 * 而不是抢占整个屏幕跳走。 */
                val (sw, sh) = ShizukuBridge.screenSize(context)
                val w = (sw * 0.72f).toInt()
                val h = (sh * 0.62f).toInt()
                val left = ((sw - w) / 2).coerceAtLeast(0)
                val top = ((sh - h) / 3).coerceAtLeast(0)
                val out = ShizukuBridge.launchFreeform(flattened, intArrayOf(left, top, left + w, top + h))
                if (out != null && !out.contains("Error", ignoreCase = true) &&
                    !out.contains("Exception", ignoreCase = true)
                ) {
                    true to "自由窗口 ${w}x$h：${out.replace("\n", " ").take(160)}"
                } else {
                    val fallback = AndroidAppBridge.launchApp(context, flattened)
                    fallback.first to ("自由窗口失败（${out ?: "无输出"}），${fallback.second}")
                }
            } else {
                AndroidAppBridge.launchApp(context, flattened)
            }
            Log.i(TAG, "启动 $flattened → $why")
            /* 回执落在请求旁边：用户在终端 cat 那个目录下的 .result 文件
             * 就能看到到底是没启动、还是启动了被系统挡回来，不用靠猜。 */
            runCatching {
                java.io.File(dir, file.name.replace(".req", ".result"))
                    .writeText("$launched $why\n")
            }
            file.delete()
        }
    }
}
