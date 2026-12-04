package com.doro.terminal.shell.desktop

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import androidx.core.content.ContextCompat
import com.doro.terminal.shell.apps.AndroidAppLaunchRelay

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DesktopDiagnostics.append(this, TAG, "onStartCommand startId=$startId")
        DesktopForegroundNotification.startForeground(this)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DesktopDiagnostics.append(this, TAG, "onTaskRemoved; keeping desktop process alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        DesktopDiagnostics.append(this, TAG, "onDestroy pid=${Process.myPid()}")
        AndroidAppLaunchRelay.stop()
        DesktopForegroundNotification.dismiss(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
