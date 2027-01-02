package com.doro.terminal.shell.desktop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.java.myapplication.MainActivity

/**
 * Foreground owner for the optional Dropbear SSH server.
 *
 * Dropbear is started as the active container user through the normal Husk
 * runtime, never as fake root. The service also implements the "后台常驻"
 * option: when disabled, removing the task stops Dropbear; when enabled, the
 * service is sticky and keeps trying to stay alive (subject to Android's
 * battery/background policies, which cannot be guaranteed by an app).
 */
class SshServerService : Service() {
    companion object {
        private const val TAG = "SshServerService"
        private const val CHANNEL_ID = "linuxhub_ssh_server"
        private const val NOTIFICATION_ID = 4202
        private const val ACTION_START = "com.doro.terminal.shell.action.SSH_START"
        private const val ACTION_STOP = "com.doro.terminal.shell.action.SSH_STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, SshServerService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SshServerService::class.java).setAction(ACTION_STOP))
        }
    }

    private val lock = Any()
    @Volatile private var process: Process? = null
    @Volatile private var startThread: Thread? = null
    @Volatile private var intentionalStop = false
    private lateinit var manager: LinuxContainerManager

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        manager = LinuxContainerManager(this)
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            return START_NOT_STICKY
        }
        if (!SshServerManager.isEnabled(this)) {
            stopServer()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        ensureServerRunning()
        return if (SshServerManager.isBackgroundResident(this)) START_STICKY else START_NOT_STICKY
    }

    private fun ensureServerRunning() {
        synchronized(lock) {
            if (process?.isAlive == true) return
            if (startThread?.isAlive == true) return
            intentionalStop = false
            SshServerManager.markStarting()
            startThread = Thread({ runStart() }, "linuxhub-ssh-start").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun runStart() {
        var started: Process? = null
        try {
            if (!SshServerManager.isEnabled(this) || intentionalStop) {
                SshServerManager.markStopped()
                return
            }
            val info = manager.prepareSshServer()
            SshServerManager.markPrepared(this, info)
            if (!SshServerManager.isEnabled(this) || intentionalStop) {
                SshServerManager.markStopped()
                return
            }
            val p = manager.startSshServerProcess()
            started = p
            synchronized(lock) {
                if (intentionalStop || !SshServerManager.isEnabled(this)) {
                    p.destroy()
                    return
                }
                process = p
            }
            SshServerManager.markRunning(this, info)
            val tail = ArrayDeque<String>()
            val reader = Thread({
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(tail) {
                                if (tail.size >= 16) tail.removeFirst()
                                tail.addLast(line)
                            }
                        }
                    }
                }
            }, "linuxhub-ssh-output").apply {
                isDaemon = true
                start()
            }
            val exit = p.waitFor()
            reader.join(1000L)
            synchronized(lock) {
                if (process === p) process = null
            }
            if (!intentionalStop && SshServerManager.isEnabled(this)) {
                val detail = synchronized(tail) { tail.joinToString("\n").trim() }
                SshServerManager.markError(detail.ifBlank { "Dropbear 已退出（code=$exit）" })
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                SshServerManager.markStopped()
            }
        } catch (failure: Throwable) {
            started?.let { p ->
                runCatching { p.destroy() }
                if (p.isAlive) runCatching { p.destroyForcibly() }
            }
            if (!intentionalStop) {
                SshServerManager.markError(failure.message ?: failure.javaClass.simpleName)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } finally {
            synchronized(lock) { startThread = null }
        }
    }

    private fun stopServer() {
        synchronized(lock) {
            intentionalStop = true
            val p = process
            process = null
            if (p != null) {
                runCatching { p.destroy() }
                if (p.isAlive) runCatching { p.destroyForcibly() }
            }
        }
        runCatching { manager.cleanupSshServerPidFile() }
        SshServerManager.markStopped()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!SshServerManager.isBackgroundResident(this)) {
            stopServer()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        synchronized(lock) {
            intentionalStop = true
            val p = process
            process = null
            if (p != null) {
                runCatching { p.destroy() }
                if (p.isAlive) runCatching { p.destroyForcibly() }
            }
        }
        runCatching { manager.cleanupSshServerPidFile() }
        if (SshServerManager.phase != SshServerManager.Phase.ERROR) {
            SshServerManager.markStopped()
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "LinuxHub SSH 服务",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "局域网 SSH 服务运行状态"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_linuxhub)
            .setContentTitle("SSH 服务运行中")
            .setContentText("端口 ${SshServerManager.PORT} · 仅公钥登录")
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
