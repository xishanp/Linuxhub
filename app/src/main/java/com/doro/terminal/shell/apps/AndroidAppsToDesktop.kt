package com.doro.terminal.shell.apps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.preference.PreferenceManager
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.tr
import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/**
 * 把用户选中的安卓应用写进 Linux 一侧的「应用抽屉」（GNOME 的显示应用程序网格）。
 *
 * 形态：`~/.local/share/applications/husk-android-*.desktop`，图标在
 * `~/.local/share/husk-android/icons/`。用户勾选哪些应用才生成哪些，不再一次性
 * 把整台手机的应用全塞进抽屉。
 *
 * 点开后由 `/usr/local/bin/husk-android-window` 在 GNOME 里创建一个独立 GTK 窗口；
 * 画面和输入通过 [AndroidWindowHost] 与 Shizuku 的虚拟显示器交换，不再走
 * freeform 或把 App 直接拉到 Android 前台。
 */
internal object AndroidAppsToDesktop {

    private const val LEGACY_DESKTOP_FOLDER = "Desktop/\u5b89\u5353\u5e94\u7528"
    private const val LAUNCHER_RELATIVE = "usr/local/bin/husk-android-launch"
    private const val WINDOW_CLIENT_RELATIVE = "usr/local/bin/husk-android-window"
    private const val WINDOW_CLIENT_ASSET = "desktop/profile/husk-android-window.py"
    private const val DESKTOP_PREFIX = "husk-android-"
    private const val MANIFEST_NAME = "manifest.txt"
    private const val MANIFEST_VERSION = "drawer-v6-wayland-app-id"
    private const val ICON_PX = 96
    private const val ICON_RENDER_PX = 144
    private const val ICON_CORNER_RADIUS_RATIO = 0.225f
    private const val PREF_SELECTED = "labsAndroidAppsSelected"
    private const val PREF_LEGACY_ENABLED = "labsAndroidApps"

    private fun preferences(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    /** 用户勾选的组件名集合（`pkg/cls`）。空集合就是抽屉里一个安卓应用也不放。 */
    fun selected(context: Context): Set<String> = runCatching {
        preferences(context).getStringSet(PREF_SELECTED, emptySet())?.toSet().orEmpty()
    }.getOrDefault(emptySet())

    fun isEnabled(context: Context): Boolean = selected(context).isNotEmpty()

    /** 返回更新后的选中集合。选择按具体 LauncherActivity 存，避免把同包入口吞掉。 */
    fun setSelected(context: Context, flattened: String, choose: Boolean): Set<String> {
        val next = selected(context).toMutableSet()
        if (choose) next += flattened else next -= flattened
        preferences(context).edit()
            .putStringSet(PREF_SELECTED, HashSet(next))
            .remove(PREF_LEGACY_ENABLED)
            .apply()
        return next.toSet()
    }

    /** 清空用户选择并撤掉所有生成的抽屉条目/图标。 */
    @Synchronized
    fun clear(context: Context) {
        preferences(context).edit()
            .remove(PREF_SELECTED)
            .remove(PREF_LEGACY_ENABLED)
            .apply()
        removeGenerated(context)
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

    @Synchronized
    fun sync(context: Context): Result {
        val appsDir = applicationsDir(context) ?: return Result(0, false, null, tr(R.string.apps_container_not_ready))
        val store = storeDir(context) ?: return Result(0, false, null, tr(R.string.apps_container_not_ready))
        return try {
            appsDir.mkdirs()
            val iconDir = File(store, "icons").apply { mkdirs() }
            makeGuestReadable(appsDir)
            makeGuestReadable(store)
            installLauncher(context)
            installWindowClient(context)
            removeLegacyDesktopFolder(context)

            val guestIconDir = "/home/${username(context)}/.local/share/husk-android/icons"
            val wanted = selected(context)
            val allApps = AndroidAppBridge.list(context)
            val apps = if (wanted.isEmpty()) {
                emptyList()
            } else {
                allApps.filter { it.component.flattenToString() in wanted }
            }
            val signature = buildString {
                append(MANIFEST_VERSION)
                append('|')
                append(apps.joinToString("|") {
                    "${it.component.flattenToString()}=${it.label.replace("|", "_")}"
                })
            }
            val manifest = File(store, MANIFEST_NAME)
            val previous = if (manifest.isFile) manifest.readText().trim() else ""
            val expectedDesktop = apps.map { desktopFileNameFor(it) }.toSet()
            val expectedIcons = apps.map { iconNameFor(it) }.toSet()

            var removed = false
            appsDir.listFiles { file -> file.name.startsWith(DESKTOP_PREFIX) }
                ?.filterNot { it.name in expectedDesktop }
                ?.forEach { if (it.delete()) removed = true }
            iconDir.listFiles()
                ?.filterNot { it.name in expectedIcons }
                ?.forEach { if (it.delete()) removed = true }

            val signatureChanged = signature != previous
            var generated = false
            if (signatureChanged || removed || !manifest.isFile) {
                for (entry in apps) writeEntry(entry, appsDir, iconDir, guestIconDir)
                manifest.writeText(signature)
                generated = true
            } else {
                // 即使用户列表没变，也补回被误删或更新时丢掉的单个文件。
                for (entry in apps) {
                    val desktopFile = File(appsDir, desktopFileNameFor(entry))
                    val iconFile = File(iconDir, iconNameFor(entry))
                    if (!desktopFile.isFile || !iconFile.isFile) {
                        writeEntry(entry, appsDir, iconDir, guestIconDir)
                        generated = true
                    }
                }
            }
            Result(
                apps.size,
                signatureChanged || removed || generated,
                appsDir.absolutePath,
                null,
            )
        } catch (failure: Throwable) {
            Result(0, false, appsDir.absolutePath, failure.message ?: failure.javaClass.simpleName)
        }
    }

    private fun writeEntry(
        entry: AndroidAppBridge.Entry,
        appsDir: File,
        iconDir: File,
        guestIconDir: String,
    ) {
        val iconFile = File(iconDir, iconNameFor(entry))
        writeIcon(entry.icon, iconFile)
        makeGuestReadable(iconFile)
        val desktopFile = File(appsDir, desktopFileNameFor(entry))
        desktopFile.writeText(desktopEntry(entry, "$guestIconDir/${iconFile.name}"))
        makeGuestReadable(desktopFile)
        desktopFile.setExecutable(true, false)
    }

    private fun removeGenerated(context: Context) {
        runCatching {
            applicationsDir(context)?.listFiles { file -> file.name.startsWith(DESKTOP_PREFIX) }
                ?.forEach { it.delete() }
        }
        runCatching {
            storeDir(context)?.let { store ->
                File(store, "icons").listFiles()?.forEach { it.delete() }
                File(store, MANIFEST_NAME).delete()
            }
        }
    }

    private fun desktopEntry(entry: AndroidAppBridge.Entry, guestIconPath: String): String {
        val flattened = entry.component.flattenToString()
        return buildString {
            appendLine("[Desktop Entry]")
            appendLine("Type=Application")
            appendLine("Version=1.1")
            appendLine("Name=${entry.label.replace("\n", " ")}")
            appendLine("Comment=${tr(R.string.apps_desktop_comment, entry.packageName)}")
            appendLine("Exec=/usr/local/bin/husk-android-launch \"$flattened\" \"${wmClassFor(entry)}\"")
            appendLine("TryExec=/usr/local/bin/husk-android-window")
            appendLine("StartupWMClass=${wmClassFor(entry)}")
            // Icon 是 guest 内路径；写宿主 filesDir 绝对路径时，PRoot 里的 GNOME 看不到，Dock 就退化成齿轮。
            appendLine("Icon=$guestIconPath")
            appendLine("Terminal=false")
            appendLine("StartupNotify=false")
            appendLine("Categories=Utility;")
            appendLine("NoDisplay=false")
            appendLine("X-Husk-Android=true")
            appendLine("X-Husk-Window=virtual-display")
            appendLine("X-Husk-Package=${entry.packageName}")
        }
    }

    private fun desktopFileNameFor(entry: AndroidAppBridge.Entry): String =
        "${wmClassFor(entry)}.desktop"

    private fun iconNameFor(entry: AndroidAppBridge.Entry): String =
        "${slugFor(entry)}-${MANIFEST_VERSION}.png"

    private fun slugFor(entry: AndroidAppBridge.Entry): String {
        val pkg = entry.packageName
        val cls = entry.component.className.substringAfterLast('.').ifEmpty { "main" }
        return "${pkg}_$cls".replace(Regex("[^A-Za-z0-9_.-]"), "_").take(120)
    }

    private fun wmClassFor(entry: AndroidAppBridge.Entry): String =
        "husk-android-${slugFor(entry).take(96)}"

    private fun writeIcon(icon: Drawable?, target: File) {
        if (icon == null) {
            target.delete()
            return
        }
        // 先按原图完整渲染到高分辨率画布，再等比缩到 96×96 做圆角裁切。
        // 不能用 BitmapShader 直接画到更小矩形：BitmapShader 默认按 1:1
        // 像素坐标映射，不设 Matrix 会把 144px 原图左上角 96×96 截出来，
        // 图标会变成放大、缺边、只剩一角的丑陋样子。
        val rendered = Bitmap.createBitmap(ICON_RENDER_PX, ICON_RENDER_PX, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, ICON_RENDER_PX, ICON_RENDER_PX)
        icon.draw(Canvas(rendered))

        val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val shader = BitmapShader(rendered, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                val scale = ICON_PX.toFloat() / ICON_RENDER_PX.toFloat()
                setScale(scale, scale)
            })
        }
        paint.shader = shader
        val radius = ICON_PX * ICON_CORNER_RADIUS_RATIO
        Canvas(bitmap).drawRoundRect(
            RectF(0f, 0f, ICON_PX.toFloat(), ICON_PX.toFloat()),
            radius,
            radius,
            paint,
        )
        rendered.recycle()
        FileOutputStream(target).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    /** guest 侧的一行启动器：直接交给 GTK 窗口客户端。 */
    private fun installLauncher(context: Context) {
        val paths = ContainerPaths(context)
        val target = File(paths.rootfsDir, LAUNCHER_RELATIVE)
        val body = """
            #!/bin/sh
            # husk-android-launch <pkg/cls> —— 由 AndroidAppsToDesktop 生成，请勿手改
            [ -n "${'$'}1" ] || exit 2
            exec /usr/local/bin/husk-android-window "${'$'}1" "${'$'}2"
        """.trimIndent() + "\n"
        if (!target.isFile || target.readText() != body) {
            target.parentFile?.mkdirs()
            target.writeText(body)
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
    }

    /** 把 guest 侧的 GTK/GStreamer 窗口客户端同步到 rootfs。 */
    private fun installWindowClient(context: Context) {
        val paths = ContainerPaths(context)
        val target = File(paths.rootfsDir, WINDOW_CLIENT_RELATIVE)
        val bytes = context.assets.open(WINDOW_CLIENT_ASSET).use { it.readBytes() }
        if (!target.isFile || !target.readBytes().contentEquals(bytes)) {
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }
        target.setReadable(true, false)
        target.setExecutable(true, false)
    }

    /** 之前那版把图标写在桌面上，现在抽屉接管，桌面那份清掉。 */
    private fun removeLegacyDesktopFolder(context: Context) {
        val paths = ContainerPaths(context)
        val username = username(context) ?: return
        File(paths.rootfsDir, "home/$username/$LEGACY_DESKTOP_FOLDER").deleteRecursively()
    }

    /**
     * Android 给应用数据目录的是 0700/0600（umask 0077），guest 里的用户读不到。
     * 抽屉这一份必须让 guest 能读，否则图标和 .desktop 都是“看不见的文件”。
     */
    private fun makeGuestReadable(target: File) {
        if (target.isDirectory) {
            target.setReadable(true, false)
            target.setExecutable(true, false)
        } else {
            target.setReadable(true, false)
        }
    }

    fun username(context: Context): String? = runCatching {
        val file = ContainerPaths(context).configFile
        if (!file.isFile) return@runCatching null
        val properties = Properties().apply { file.inputStream().use { load(it) } }
        properties.getProperty("username")?.trim()?.ifEmpty { null }
    }.getOrNull() ?: "husk"
}
