package com.doro.terminal.shell.apps

import android.content.Context
import java.util.concurrent.TimeUnit

/**
 * 实验室 · 安卓直通。
 *
 * 只存两样东西：总开关 + 选中的应用（按 `GuestGuiApps.Entry.source`，和
 * 独立应用模式共用同一套 `.desktop` 来源键）。被选中的 Linux 应用在独立应用
 * 窗口里运行时，默认能看到安卓文件、能跑安卓命令。
 */
internal object AndroidBridgeSettings {
    private const val PREFS = "linuxhub_android_bridge"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SELECTED = "selected"
    private const val KEY_AUTH_MODE = "auth_mode"

    const val AUTH_SHIZUKU = "shizuku"
    const val AUTH_ROOT = "root"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun selected(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SELECTED, emptySet())?.toSet().orEmpty()

    fun setSelected(context: Context, source: String, choose: Boolean): Set<String> {
        val next = selected(context).toMutableSet()
        if (choose) next += source else next -= source
        prefs(context).edit().putStringSet(KEY_SELECTED, HashSet(next)).apply()
        return next.toSet()
    }

    fun clearSelected(context: Context) {
        prefs(context).edit().remove(KEY_SELECTED).apply()
    }

    fun authMode(context: Context): String =
        prefs(context).getString(KEY_AUTH_MODE, AUTH_SHIZUKU) ?: AUTH_SHIZUKU

    fun setAuthMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_AUTH_MODE, mode).apply()
    }

    /** 这个应用在独立应用窗口里运行时是否走安卓直通。 */
    fun activeFor(context: Context, source: String): Boolean =
        enabled(context) && source in selected(context)
}

/**
 * 安卓直通的两种宿主授权：Root（su）或 Shizuku（shell uid 2000）。
 * Root 检测会阻塞，必须放 IO 线程调用；结果缓存供列表页显示。
 */
internal object AndroidBridgeAuth {
    @Volatile
    private var rootChecked = false

    @Volatile
    private var rootGranted = false

    private val suPaths = listOf("su", "/system/bin/su", "/system/xbin/su", "/sbin/su")

    fun rootState(): Boolean? = if (rootChecked) rootGranted else null

    /** 阻塞：探测 su，必要时会弹 Magisk 的授权框。 */
    fun checkRoot(): Boolean {
        var granted = false
        for (bin in suPaths) {
            val ok = runCatching {
                val proc = ProcessBuilder(bin, "-c", "id").redirectErrorStream(true).start()
                val output = proc.inputStream.bufferedReader().use { it.readText() }
                if (!proc.waitFor(6, TimeUnit.SECONDS)) {
                    proc.destroy()
                    return@runCatching false
                }
                output.contains("uid=0")
            }.getOrDefault(false)
            if (ok) {
                granted = true
                break
            }
        }
        rootChecked = true
        rootGranted = granted
        return granted
    }

    fun authorized(context: Context): Boolean =
        when (AndroidBridgeSettings.authMode(context)) {
            AndroidBridgeSettings.AUTH_ROOT -> rootChecked && rootGranted
            else -> ShizukuBridge.state(context) == ShizukuBridge.State.READY
        }

    /** 按用户选中的授权方式启动一个可交互的 `/system/bin/sh`。 */
    fun openShell(context: Context, command: String): Process? =
        if (AndroidBridgeSettings.authMode(context) == AndroidBridgeSettings.AUTH_ROOT) {
            openRootProcess(command)
        } else {
            ShizukuBridge.openProcess(command)
        }

    private fun openRootProcess(command: String): Process? {
        for (bin in suPaths) {
            val proc = runCatching {
                ProcessBuilder(bin, "-c", command).start()
            }.getOrNull()
            if (proc != null) return proc
        }
        return null
    }
}
