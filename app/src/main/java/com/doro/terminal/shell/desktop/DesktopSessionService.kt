package com.doro.terminal.shell.desktop

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.os.IBinder
import android.os.Process
import androidx.core.content.ContextCompat
import com.doro.terminal.shell.apps.AndroidAppLaunchRelay
import com.doro.terminal.shell.apps.GuestAppSession
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File

/**
 * Foreground owner for the main app process.
 *
 * The guest/GNOME child processes are launched from this process. Keeping this
 * process in the foreground prevents task removal from killing the session
 * owner while the user briefly leaves the desktop task.
 */
class DesktopSessionService : Service() {
    companion object {
        private const val TAG = "DesktopSessionService"
        const val UI_STATE_PREFERENCES = "linuxhub_ui_state"
        const val RETURN_TO_TERMINAL_KEY = "return_to_terminal"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, DesktopSessionService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DesktopSessionService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        DesktopDiagnostics.append(this, TAG, "onCreate pid=${Process.myPid()}")
        DesktopForegroundNotification.startForeground(this)
        /* 桌面一起来就把安卓应用同步到 ~/Desktop/安卓应用，并开始接收桌面图标的启动请求。 */
        AndroidAppLaunchRelay.start(this)
        /* 默认浏览器：会话期间每 2 秒对一次账，用户在浏览器里点「设为默认」当场生效。 */
        startNetStatsFeeder()
    }

    /**
     * 把 Android 侧的真实收发字节喂给容器：每 2 秒写
     * `<rootfs>/run/husk/netstats`（rx/tx 两行）。Husk 的 path-shim 拿它合成
     * `/proc/net/dev` —— app 域里内核对 /proc/net/dev 回 EACCES，netlink 的
     * IFLA_STATS64 也被过滤，TrafficStats 是唯一能拿到真数的地方。
     * 写的是本 app uid 的流量，也就是这个容器自己的流量。
     */
    private fun startNetStatsFeeder() {
        if (netStatsThread != null) return
        val rootfs = runCatching { ContainerPaths(this).rootfsDir }.getOrNull() ?: return
        val out = File(rootfs, "run/husk/netstats")
        val uid = Process.myUid()
        val t = Thread({
            while (!Thread.currentThread().isInterrupted) {
                try {
                    var rx = TrafficStats.getUidRxBytes(uid)
                    var tx = TrafficStats.getUidTxBytes(uid)
                    if (rx < 0 || tx < 0) {
                        rx = TrafficStats.getTotalRxBytes()
                        tx = TrafficStats.getTotalTxBytes()
                    }
                    if (rx >= 0 && tx >= 0) {
                        out.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
                        out.writeText("rx $rx\ntx $tx\n")
                        out.setReadable(true, false)
                    }
                } catch (_: Throwable) {
                }
                try {
                    Thread.sleep(2000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "husk-netstats")
        t.isDaemon = true
        t.start()
        netStatsThread = t
    }

    private var netStatsThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DesktopDiagnostics.append(this, TAG, "onStartCommand startId=$startId")
        DesktopForegroundNotification.startForeground(this)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 一个独立应用 = 一个 Android 任务，可能同时存在多个任务卡片。这里只在
        // 最近任务里已经没有任何 GuestAppActivity 时才收会话；不能因为划掉其中
        // 一个任务就把其它独立应用或主应用链路的会话一起停掉。
        if (GuestAppSession.isActive()) {
            DesktopDiagnostics.append(this, TAG, "onTaskRemoved; checking remaining guest tasks")
            runCatching { GuestAppSession.stopIfNoGuestTasks(applicationContext) }
                .onFailure { DesktopDiagnostics.append(this, TAG, "guest stop failed: ${it.message}") }
        } else {
            DesktopDiagnostics.append(this, TAG, "onTaskRemoved; keeping desktop process alive")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        DesktopDiagnostics.append(this, TAG, "onDestroy pid=${Process.myPid()}")
        netStatsThread?.interrupt()
        netStatsThread = null
        AndroidAppLaunchRelay.stop()
        DesktopForegroundNotification.dismiss(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
