package com.doro.terminal.shell.apps

import android.content.Context
import android.util.Log

/**
 * Keeps the Android-window broker alive for the lifetime of the GNOME desktop
 * session and refreshes the selected app entries in the application drawer.
 *
 * Launching is no longer done here through freeform or an external Activity
 * start. The desktop entries invoke the guest GTK client, which connects to
 * [AndroidWindowHost] and opens an independent window inside GNOME.
 */
internal object AndroidAppLaunchRelay {

    private const val TAG = "HuskAndroidRelay"
    private const val RESYNC_MS = 20_000L

    @Volatile private var thread: Thread? = null
    @Volatile private var running = false

    fun start(context: Context) {
        if (running) return
        val app = context.applicationContext
        AndroidWindowHost.start(app)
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
        AndroidWindowHost.stop()
    }

    private fun loop(context: Context) {
        sync(context)
        while (running) {
            try {
                Thread.sleep(RESYNC_MS)
            } catch (interrupted: InterruptedException) {
                return
            }
            sync(context)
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
}
