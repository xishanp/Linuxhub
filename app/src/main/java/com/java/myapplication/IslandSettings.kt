package com.java.myapplication

import android.content.Context

/** 上岛是本地开关；公开 Live Updates 能力由系统支持情况决定。 */
internal object IslandSettings {
    private const val PREFS = "linuxhub_island"
    private const val KEY_ENABLED = "enabled"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

}
