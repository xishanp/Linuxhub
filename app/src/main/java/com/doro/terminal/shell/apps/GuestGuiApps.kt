package com.doro.terminal.shell.apps

import android.content.Context
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File

/**
 * 读 guest 里已经装好的图形应用（`.desktop` 入口）。
 *
 * 这就是「下载过的 deb 装完之后能不能被外面看见」的地基：deb 装完，入口一定落在
 * `~/.local/share/applications` 或 `/usr/share/applications`。我们只读、不改。
 */
internal object GuestGuiApps {

    data class Entry(val name: String, val exec: String, val icon: String?, val source: String)

    fun list(context: Context, limit: Int = 200): List<Entry> = runCatching {
        val paths = ContainerPaths(context)
        val user = AndroidAppsToDesktop.username(context) ?: return emptyList()
        val roots = listOf(
            File(paths.rootfsDir, "home/$user/.local/share/applications"),
            File(paths.rootfsDir, "usr/share/applications"),
        )
        val out = ArrayList<Entry>(64)
        for (dir in roots) {
            dir.listFiles { file -> file.isFile && file.name.endsWith(".desktop") }?.forEach { file ->
                val entry = runCatching { parse(file) }.getOrNull() ?: return@forEach
                if (entry == null) return@forEach
                if (out.none { it.name == entry.name }) out += entry
            }
        }
        out.sortedBy { it.name.lowercase() }.take(limit)
    }.getOrDefault(emptyList())

    private fun parse(file: File): Entry? {
        var name: String? = null
        var exec: String? = null
        var icon: String? = null
        var noDisplay = false
        var type: String? = null
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("[")) break  // 只看第一个 section
                when {
                    trimmed.startsWith("Name=") && name == null -> name = trimmed.removePrefix("Name=")
                    trimmed.startsWith("Exec=") && exec == null -> exec = trimmed.removePrefix("Exec=")
                    trimmed.startsWith("Icon=") && icon == null -> icon = trimmed.removePrefix("Icon=")
                    trimmed.startsWith("Type=") && type == null -> type = trimmed.removePrefix("Type=")
                    trimmed == "NoDisplay=true" -> noDisplay = true
                }
            }
        }
        if (noDisplay) return null
        if (!type.isNullOrEmpty() && type != "Application") return null
        val displayName = name?.takeIf { it.isNotBlank() } ?: return null
        return Entry(displayName, exec.orEmpty(), icon, file.name)
    }
}
