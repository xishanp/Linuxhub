package com.doro.terminal.shell.desktop

import android.content.Context
import android.util.Log
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import com.doro.terminal.shell.linux.LinuxContainerManager
import java.io.File

/**
 * 远程接管期间把 guest 的光标藏掉，让浏览器画系统真光标。
 *
 * 效果：鼠标是**本地**的，移动零延迟；画面内容仍然有一圈回路延迟。
 * 这是唯一能真正去掉"鼠标拖手"的做法——只要光标还在视频里，它就一定落后一帧。
 *
 * 关掉开关（实验室里的「本地光标」）就完全不碰 guest，回到原来的行为。
 */
internal object GuestCursor {

    private const val TAG = "HuskCursor"
    const val PREF_LOCAL_CURSOR = "remoteLocalCursor"
    private const val BACKUP_FILE = ".husk-cursor-theme-backup"

    fun localCursorEnabled(context: Context): Boolean = runCatching {
        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_LOCAL_CURSOR, true)
    }.getOrDefault(true)

    fun hide(context: Context) {
        if (!localCursorEnabled(context)) return
        if (!BlankCursorTheme.ensure(context)) {
            Log.w(TAG, "透明光标主题生成失败，保持原样")
            return
        }
        val current = run(context, "gsettings get org.gnome.desktop.interface cursor-theme 2>/dev/null")
        val previous = current?.substringAfter("cur=", "")?.trim()?.trim('\'')?.ifEmpty { null }
        if (previous != null && previous != BlankCursorTheme.THEME_NAME) saveBackup(context, previous)
        run(context, "gsettings set org.gnome.desktop.interface cursor-theme '${BlankCursorTheme.THEME_NAME}'")
        Log.i(TAG, "guest 光标已隐藏（本地光标接管）")
    }

    fun restore(context: Context) {
        val previous = loadBackup(context) ?: return
        run(context, "gsettings set org.gnome.desktop.interface cursor-theme '$previous'")
        Log.i(TAG, "guest 光标已恢复：$previous")
    }

    private fun run(context: Context, command: String): String? = runCatching {
        val user = AndroidAppsToDesktop.username(context) ?: return null
        val script = buildString {
            appendLine("export DBUS_SESSION_BUS_ADDRESS='unix:abstract=linuxhub-session-bus-$user'")
            appendLine("cur=\$(gsettings get org.gnome.desktop.interface cursor-theme 2>/dev/null || true)")
            appendLine("echo \"cur=\$cur\"")
            appendLine("$command 2>/dev/null || true")
        }
        LinuxContainerManager(context.applicationContext)
            .executeContainerCommand(script, timeoutMs = 15_000)
            .output
    }.getOrNull()

    private fun backupFile(context: Context): File =
        File(context.filesDir, BACKUP_FILE)

    private fun saveBackup(context: Context, theme: String) {
        runCatching { backupFile(context).writeText(theme) }
    }

    private fun loadBackup(context: Context): String? = runCatching {
        val file = backupFile(context)
        if (!file.isFile) return null
        file.readText().trim().ifEmpty { null }
    }.getOrNull()
}
