package com.doro.terminal.shell.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/**
 * 把安卓应用摆进 Linux 一侧的「应用抽屉」（GNOME 的显示应用程序网格）。
 *
 * 形态：写 `~/.local/share/applications/husk-android-*.desktop`，这是 XDG 标准
 * 位置，GNOME / KDE / Xfce 都认，不需要改任何桌面代码。图标在
 * `~/.local/share/husk-android/icons/`。
 *
 * 双击之后不是「在桌面里嵌一个安卓窗口」——那要 ActivityView，拿不到权限
 * （见 [AndroidAppBridge]）——而是把启动请求投给宿主，由宿主起真实的安卓应用。
 * 所以点开就是原生应用：它自己的进程、自己的窗口，中间没有任何编码或转发。
 *
 * 只写文件，不碰容器、不碰会话。
 */
internal object AndroidAppsToDesktop {

    /** 旧版放桌面的位置，现在只用来清理。 */
    private const val LEGACY_DESKTOP_FOLDER = "Desktop/安卓应用"
    private const val LAUNCHER_RELATIVE = "usr/local/bin/husk-android-launch"
    private const val DESKTOP_PREFIX = "husk-android-"
    private const val MANIFEST_NAME = "manifest.txt"
    private const val ICON_PX = 96

    /** 实验室里「安卓应用原生加载」的开关。默认关：不碰抽屉、不写任何文件。 */
    const val PREF_ENABLED = "labsAndroidApps"

    fun isEnabled(context: Context): Boolean = runCatching {
        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_ENABLED, false)
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            android.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .edit().putBoolean(PREF_ENABLED, enabled).apply()
        }
        if (!enabled) clear(context)
    }

    /** 关掉时把手写进去的东西全撤掉，抽屉回到原样。 */
    fun clear(context: Context) {
        runCatching {
            applicationsDir(context)?.listFiles { file -> file.name.startsWith(DESKTOP_PREFIX) }
                ?.forEach { it.delete() }
            val store = storeDir(context)
            File(store ?: return@runCatching, "icons").listFiles()?.forEach { it.delete() }
            File(store ?: return@runCatching, MANIFEST_NAME).delete()
        }
    }

    data class Result(
        val count: Int,
        val changed: Boolean,
        val location: String?,
        val error: String? = null,
    )

    /** `~/.local/share/applications`，抽屉真正读的地方。 */
    fun applicationsDir(context: Context): File? = guestData(context, "applications")

    /** 我们自己的清单 / 图标。 */
    private fun storeDir(context: Context): File? = guestData(context, "husk-android")

    private fun guestData(context: Context, child: String): File? = runCatching {
        val paths = ContainerPaths(context)
        if (!paths.rootfsDir.isDirectory) return null
        val username = username(context) ?: return null
        File(paths.rootfsDir, "home/$username/.local/share/$child")
    }.getOrNull()

    /** 请求落盘的目录（guest 侧写、宿主侧读）。 */
    fun requestsDir(context: Context): File? = runCatching {
        val paths = ContainerPaths(context)
        if (!paths.rootfsDir.isDirectory) return null
        val username = username(context) ?: return null
        File(paths.rootfsDir, "home/$username/.local/share/husk-android/requests")
    }.getOrNull()

    fun sync(context: Context): Result {
        if (!isEnabled(context)) return Result(0, false, null, "实验室未开启")
        val appsDir = applicationsDir(context) ?: return Result(0, false, null, "容器未就绪")
        val store = storeDir(context) ?: return Result(0, false, null, "容器未就绪")
        return try {
            appsDir.mkdirs()
            val iconDir = File(store, "icons").apply { mkdirs() }
            requestsDir(context)?.let { makeGuestWritable(it.parentFile); makeGuestWritable(it) }
            makeGuestReadable(appsDir)
            makeGuestReadable(store)
            installLauncher(context)
            removeLegacyDesktopFolder(context)

            val apps = AndroidAppBridge.list(context)
            val signature = apps.joinToString("|") { it.component.flattenToString() }
            val manifest = File(store, MANIFEST_NAME)
            val previous = if (manifest.isFile) manifest.readText().trim() else ""
            if (apps.isEmpty()) return Result(0, false, appsDir.absolutePath, "应用列表为空")
            if (signature == previous) return Result(apps.size, false, appsDir.absolutePath, null)

            val keep = HashSet<String>(apps.size * 2)
            for (entry in apps) {
                val slug = slugFor(entry)
                val iconFile = File(iconDir, "$slug.png")
                writeIcon(entry.icon, iconFile)
                makeGuestReadable(iconFile)
                val desktopFile = File(appsDir, "$DESKTOP_PREFIX$slug.desktop")
                desktopFile.writeText(desktopEntry(entry, iconFile))
                makeGuestReadable(desktopFile)
                desktopFile.setExecutable(true, false)
                keep += desktopFile.name
                keep += iconFile.name
            }
            // 卸载掉的应用：抽屉里的条目和图标一起清掉。
            appsDir.listFiles { file -> file.name.startsWith(DESKTOP_PREFIX) }
                ?.filterNot { it.name in keep }
                ?.forEach { it.delete() }
            iconDir.listFiles()?.filterNot { it.name in keep }?.forEach { it.delete() }
            manifest.writeText(signature)
            Result(apps.size, true, appsDir.absolutePath, null)
        } catch (failure: Throwable) {
            Result(0, false, appsDir.absolutePath, failure.message ?: failure.javaClass.simpleName)
        }
    }

    private fun desktopEntry(entry: AndroidAppBridge.Entry, icon: File): String {
        val flattened = entry.component.flattenToString()
        return buildString {
            appendLine("[Desktop Entry]")
            appendLine("Type=Application")
            appendLine("Version=1.1")
            appendLine("Name=${entry.label.replace("\n", " ")}")
            appendLine("Comment=安卓应用 · ${entry.packageName}")
            appendLine("Exec=/usr/local/bin/husk-android-launch \"$flattened\"")
            appendLine("Icon=${icon.absolutePath}")
            appendLine("Terminal=false")
            appendLine("StartupNotify=false")
            appendLine("Categories=Utility;")
            appendLine("NoDisplay=false")
            appendLine("X-Husk-Android=true")
            appendLine("X-Husk-Package=${entry.packageName}")
        }
    }

    private fun slugFor(entry: AndroidAppBridge.Entry): String {
        val pkg = entry.packageName
        val cls = entry.component.className.substringAfterLast('.').ifEmpty { "main" }
        return "${pkg}_$cls".replace(Regex("[^A-Za-z0-9_.-]"), "_").take(120)
    }

    private fun writeIcon(icon: Drawable?, target: File) {
        if (icon == null) {
            target.delete()
            return
        }
        val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        icon.setBounds(0, 0, ICON_PX, ICON_PX)
        icon.draw(canvas)
        FileOutputStream(target).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    /** guest 侧的一行启动器：把请求原子落盘，宿主 150ms 收一次。 */
    private fun installLauncher(context: Context) {
        val paths = ContainerPaths(context)
        val target = File(paths.rootfsDir, LAUNCHER_RELATIVE)
        val body = """
            #!/bin/sh
            # husk-android-launch <pkg/cls> —— 由 AndroidAppsToDesktop 生成，请勿手改
            [ -n "${'$'}1" ] || exit 2
            dir="${'$'}{XDG_DATA_HOME:-${'$'}HOME/.local/share}/husk-android/requests"
            mkdir -p "${'$'}dir" 2>/dev/null || exit 1
            tmp="${'$'}dir/.$$.tmp"
            printf '%s\n' "${'$'}1" > "${'$'}tmp" || exit 1
            mv "${'$'}tmp" "${'$'}dir/$(date +%s%N)-$$.req" || exit 1
        """.trimIndent() + "\n"
        if (target.isFile && target.readText() == body) {
            target.setExecutable(true, false)
            return
        }
        target.parentFile?.mkdirs()
        target.writeText(body)
        target.setExecutable(true, false)
    }

    /** 之前那版把图标写在桌面上，现在抽屉接管，桌面那份清掉。 */
    private fun removeLegacyDesktopFolder(context: Context) {
        val paths = ContainerPaths(context)
        val username = username(context) ?: return
        File(paths.rootfsDir, "home/$username/$LEGACY_DESKTOP_FOLDER").deleteRecursively()
    }

    /**
     * 安卓给应用数据目录的是 0700/0600（umask 0077），guest 里的 husk 用户读不到。
     * 抽屉这一份必须让 guest 能读，否则图标和 .desktop 都是"看不见的文件"。
     */
    private fun makeGuestReadable(target: File) {
        if (target.isDirectory) {
            target.setReadable(true, false)
            target.setExecutable(true, false)
        } else {
            target.setReadable(true, false)
        }
    }

    /** 请求目录反过来：guest 要往里写，所以放开写权限。 */
    private fun makeGuestWritable(dir: File?) {
        if (dir == null) return
        dir.mkdirs()
        dir.setReadable(true, false)
        dir.setWritable(true, false)
        dir.setExecutable(true, false)
    }

    fun username(context: Context): String? = runCatching {
        val file = ContainerPaths(context).configFile
        if (!file.isFile) return@runCatching null
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        properties.getProperty("username")?.trim()?.ifEmpty { null }
    }.getOrNull() ?: "husk"
}
