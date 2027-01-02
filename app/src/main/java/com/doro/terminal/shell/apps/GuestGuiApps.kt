package com.doro.terminal.shell.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.linux.LinuxContainerManager
import java.io.File

/**
 * 读 guest 里已经装好的图形应用（`.desktop` 入口）。
 *
 * 这就是「下载过的 deb 装完之后能不能被外面看见」的地基：deb 装完，入口一定落在
 * `~/.local/share/applications` 或 `/usr/share/applications`。我们只读、不改。
 */
internal object GuestGuiApps {

    data class Entry(
        val name: String,
        val exec: String,
        val icon: String?,
        val source: String,
        val iconPath: String? = null,
    )

    /** 用户自定义名称/图标（按 .desktop 文件名持久化，固定快捷方式也共用）。 */
    private const val PREFS = "linuxhub_guest_apps"
    private const val NAME_PREFIX = "name:"
    private const val ICON_PREFIX = "icon:"
    private const val SELECTED_PREFIX = "selected:"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun displayName(context: Context, entry: Entry): String =
        prefs(context).getString(NAME_PREFIX + entry.source, null)
            ?.takeIf { it.isNotBlank() } ?: entry.name

    fun customIconPath(context: Context, entry: Entry): String? =
        prefs(context).getString(ICON_PREFIX + entry.source, null)
            ?.takeIf { it.isNotBlank() && File(it).isFile }

    fun setDisplayName(context: Context, entry: Entry, name: String?) {
        val normalized = name?.trim().orEmpty()
        val edit = prefs(context).edit()
        if (normalized.isEmpty()) edit.remove(NAME_PREFIX + entry.source)
        else edit.putString(NAME_PREFIX + entry.source, normalized.take(80))
        edit.apply()
    }

    fun setCustomIcon(context: Context, entry: Entry, file: File?) {
        val edit = prefs(context).edit()
        val old = customIconPath(context, entry)
        if (file == null || !file.isFile) {
            edit.remove(ICON_PREFIX + entry.source)
            if (old != null) runCatching { File(old).delete() }
        } else {
            edit.putString(ICON_PREFIX + entry.source, file.absolutePath)
        }
        edit.apply()
    }

    fun clearCustomization(context: Context, entry: Entry) {
        setDisplayName(context, entry, null)
        setCustomIcon(context, entry, null)
    }

    /** 用户在三级选择页勾选的 DEB 应用；独立应用主页只展示这些应用。 */
    fun selected(context: Context): Set<String> =
        prefs(context).all
            .filter { (key, value) -> key.startsWith(SELECTED_PREFIX) && value == true }
            .keys
            .map { it.removePrefix(SELECTED_PREFIX) }
            .toSet()

    fun setSelected(context: Context, entry: Entry, selected: Boolean) {
        val edit = prefs(context).edit()
        val key = SELECTED_PREFIX + entry.source
        if (selected) edit.putBoolean(key, true) else edit.remove(key)
        edit.apply()
    }

    fun clearSelected(context: Context) {
        val edit = prefs(context).edit()
        prefs(context).all.keys
            .filter { it.startsWith(SELECTED_PREFIX) }
            .forEach { edit.remove(it) }
        edit.apply()
    }

    /**
     * 取应用自己的真实图标，不画 LinuxHub 角标；用于选择页和已选择列表。
     * PNG 直接解码；SVG 在 guest 里转成 PNG 后缓存，避免每次重组重复跑命令。
     */
    fun iconBitmap(context: Context, entry: Entry, targetPx: Int = 96): Bitmap? {
        customIconPath(context, entry)?.let { path ->
            return runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }
        val source = GuestAppShortcuts.findIconFile(context, entry) ?: return null
        if (source.extension.equals("png", ignoreCase = true)) {
            return runCatching { BitmapFactory.decodeFile(source.path) }.getOrNull()
        }
        if (!source.extension.equals("svg", ignoreCase = true)) return null
        val cacheDir = File(context.filesDir, "guest-app-icon-cache").apply { mkdirs() }
        val cache = File(cacheDir, "${GuestAppShortcuts.id(entry)}-${source.name}-${source.length()}-$targetPx.png")
        if (cache.isFile && cache.length() > 0L) {
            return runCatching { BitmapFactory.decodeFile(cache.path) }.getOrNull()
        }
        return runCatching {
            val paths = ContainerPaths(context)
            val guestSvg = "/" + source.relativeTo(paths.rootfsDir).path
            val guestOut = "/tmp/linuxhub-guest-icon-${GuestAppShortcuts.id(entry)}.png"
            val hostOut = File(paths.rootfsDir, guestOut.trimStart('/'))
            val manager = LinuxContainerManager(context.applicationContext)
            val size = targetPx.coerceIn(32, 256)
            var converted = manager.executeContainerCommand(
                "command -v rsvg-convert >/dev/null 2>&1 && " +
                    "rsvg-convert -w $size -h $size '$guestSvg' -o '$guestOut'",
                timeoutMs = 20_000,
            ).exitCode == 0 && hostOut.isFile && hostOut.length() > 0
            if (!converted) {
                converted = manager.executeContainerCommand(
                    "gdk-pixbuf-thumbnailer -s $size '$guestSvg' '$guestOut'",
                    timeoutMs = 20_000,
                ).exitCode == 0 && hostOut.isFile && hostOut.length() > 0
            }
            if (!converted) return@runCatching null
            hostOut.copyTo(cache, overwrite = true)
            BitmapFactory.decodeFile(cache.path)
        }.getOrNull()
    }

    /** Pick the .desktop Name[] variant matching the selected app/desktop language. */
    private fun nameKeys(language: String): List<String> {
        val keys = ArrayList<String>(8)
        when {
            language.startsWith("zh", ignoreCase = true) -> {
                keys += "Name[zh_CN]"
                keys += "Name[zh_Hans]"
                keys += "Name[zh_Hans_CN]"
                keys += "Name[zh]"
            }
            language.startsWith("ru", ignoreCase = true) -> {
                keys += "Name[ru_RU]"
                keys += "Name[ru]"
            }
            else -> {
                keys += "Name[en_US]"
                keys += "Name[en]"
            }
        }
        keys += "Name"
        return keys
    }

    fun list(context: Context, limit: Int = 200): List<Entry> = runCatching {
        val paths = ContainerPaths(context)
        val user = AndroidAppsToDesktop.username(context) ?: return emptyList()
        val language = L10n.resolveLanguage(context)
        val roots = listOf(
            File(paths.rootfsDir, "home/$user/.local/share/applications"),
            File(paths.rootfsDir, "usr/share/applications"),
        )
        val out = ArrayList<Entry>(64)
        for (dir in roots) {
            dir.listFiles { file -> file.isFile && file.name.endsWith(".desktop") }?.forEach { file ->
                val entry = runCatching { parse(file, language) }.getOrNull() ?: return@forEach
                if (entry == null) return@forEach
                // 按 .desktop 文件名去重：不同应用可能同名（例如多个 “Settings”），
                // 按显示名去重会把后面的应用直接吞掉。
                if (out.none { it.source == entry.source }) out += entry
            }
        }
        out.sortedBy { it.name.lowercase() }.take(limit)
    }.getOrDefault(emptyList())

    private fun parse(file: File, language: String): Entry? {
        val wantedNames = nameKeys(language)
        val names = LinkedHashMap<String, String>()
        var exec: String? = null
        var icon: String? = null
        var noDisplay = false
        var type: String? = null
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                // 只看第一个 [Desktop Entry] section；遇到其它 section（[Desktop Action …]）
                // 才停。以前遇到第一个 `[` 就 break，而文件开头正好是 `[Desktop Entry]`，
                // 结果所有 .desktop 都被判成空条目。
                if (trimmed.startsWith("[")) {
                    if (trimmed == "[Desktop Entry]") continue
                    break
                }
                when {
                    trimmed.startsWith("Name[") -> {
                        val end = trimmed.indexOf(']')
                        if (end > 5) names[trimmed.substring(0, end + 1)] =
                            trimmed.substring(end + 1).removePrefix("=")
                    }
                    trimmed.startsWith("Name=") && !names.containsKey("Name") ->
                        names["Name"] = trimmed.removePrefix("Name=")
                    trimmed.startsWith("Exec=") && exec == null -> exec = trimmed.removePrefix("Exec=")
                    trimmed.startsWith("Icon=") && icon == null -> icon = trimmed.removePrefix("Icon=")
                    trimmed.startsWith("Type=") && type == null -> type = trimmed.removePrefix("Type=")
                    trimmed == "NoDisplay=true" -> noDisplay = true
                }
            }
        }
        if (noDisplay) return null
        if (!type.isNullOrEmpty() && type != "Application") return null
        val displayName = wantedNames.firstNotNullOfOrNull { names[it]?.takeIf(String::isNotBlank) }
            ?: names["Name"]?.takeIf { it.isNotBlank() }
            ?: return null
        return Entry(displayName, exec.orEmpty(), icon, file.name)
    }
}
