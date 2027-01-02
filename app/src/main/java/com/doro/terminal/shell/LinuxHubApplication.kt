package com.doro.terminal.shell

import android.app.Application
import android.content.Context

class LinuxHubApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        L10n.init(base)
    }

    override fun onCreate() {
        super.onCreate()
        L10n.init(this)
    }
}
