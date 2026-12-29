package com.doro.terminal.shell.apps

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.tr
import java.io.File
import java.security.MessageDigest

/**
 * 实验室 · 「deb 应用上桌面」的快捷方式。
 *
 * 三件事，各管一段：
 * 1. **找图标**：`.desktop` 里只有 `Icon=<名字>`，不是路径。按 hicolor/Adwaita 的常见
 *    尺寸逐个试 `apps/<名字>.{png,svg}`，最后试 `usr/share/pixmaps`。
 * 2. **出 192×192 的图**：Android 解不了 SVG，所以 SVG 交给 guest 里已经装着的
 *    librsvg（`rsvg-convert`）转成 PNG。Android 13 桌面不给快捷方式叠角标，由 App
 *    侧把 LinuxHub 图标烧到右下角；Android 17（API 37+）桌面自己会叠系统快捷方式
 *    角标，再烧一枚就会叠成两个角标，所以 37+ 不再自绘。
 * 3. **请求固定到桌面**：我们不是 launcher，唯一合规做法是
 *    `ShortcutManagerCompat.requestPinShortcut()` —— 系统会弹一次确认，用户点了才落。
 *
 * 失败一律带原因回去，不装作成功。
 */
internal object GuestAppShortcuts {

    /** 快捷方式点开时带给 MainActivity 的参数：目标 `.desktop` 的文件名。 */
    const val EXTRA_GUEST_APP = "com.doro.terminal.shell.extra.GUEST_APP"
    const val EXTRA_GUEST_APP_START = "com.doro.terminal.shell.extra.GUEST_APP_START"

    private const val ICON_PX = 192

    data class PinResult(val ok: Boolean, val message: String)

    fun id(entry: GuestGuiApps.Entry): String = sha1(entry.source).take(16)

    /**
     * 在 rootfs 里找图标源文件。返回的可能是 `.png`，也可能是 `.svg`/`.xpm`
     * （后两者要转，转不了就当没有）。
     */
    fun findIconFile(context: Context, entry: GuestGuiApps.Entry): File? {
        val raw = entry.icon?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val paths = ContainerPaths(context)
        if (raw.startsWith("/")) {
            return File(paths.rootfsDir, raw.trimStart('/')).takeIf { it.isFile }
        }
        val themes = listOf("hicolor", "Adwaita", "Yaru", "ubuntu-mono-dark")
        val sizes = listOf("256x256", "192x192", "128x128", "96x96", "64x64", "48x48", "scalable")
        // PNG 优先：容器里没有 rsvg-convert，SVG 往往转不出来，最后只能退回
        // LinuxHub 默认图标。Yaru 等主题里本来就有现成的 256x256 PNG，
        // 先把所有主题的 PNG 找完，再考虑 SVG。
        for (theme in themes) {
            for (size in sizes) {
                val f = File(paths.rootfsDir, "usr/share/icons/$theme/$size/apps/$raw.png")
                if (f.isFile) return f
            }
        }
        for (theme in themes) {
            for (size in sizes) {
                val f = File(paths.rootfsDir, "usr/share/icons/$theme/$size/apps/$raw.svg")
                if (f.isFile) return f
            }
        }
        for (ext in listOf("png", "svg")) {
            val f = File(paths.rootfsDir, "usr/share/pixmaps/$raw.$ext")
            if (f.isFile) return f
        }
        return null
    }

    /**
     * 产出可以直接塞进 ShortcutInfo 的 PNG。
     *
     * @param rasterizeSvg 把 rootfs 里的 svg 转成宿主机上能读的 png；由调用方注入
     *   （它要跑 guest 命令）。返回 null 表示这条链路不可用。
     */
    fun prepareIcon(
        context: Context,
        entry: GuestGuiApps.Entry,
        rasterizeSvg: (svg: File, out: File) -> Boolean,
    ): File? {
        // 用户选过的图片优先于 rootfs 图标；固定到桌面和列表使用同一张。
        GuestGuiApps.customIconPath(context, entry)?.let { custom ->
            val customFile = File(custom)
            if (customFile.isFile) {
                val outDir = File(context.filesDir, "shortcuts").apply { mkdirs() }
                val variant = if (systemDrawsShortcutBadge()) "-nobadge" else ""
                val target = File(outDir, "${id(entry)}-custom$variant.png")
                if (!target.isFile || target.lastModified() < customFile.lastModified()) {
                    runCatching {
                        val base = BitmapFactory.decodeFile(customFile.path) ?: return@runCatching
                        composeIcon(context, base).compress(Bitmap.CompressFormat.PNG, 100, target.outputStream())
                    }
                }
                if (target.isFile && target.length() > 0) return target
            }
        }
        val source = findIconFile(context, entry) ?: return null
        val outDir = File(context.filesDir, "shortcuts").apply { mkdirs() }
        // 缓存键必须带源文件指纹：之前用固定名字 `id.png`，第一次固定时
        // SVG 转换失败、缓存里落的是「默认图标」，之后即使修好转换也一直命中
        // 旧缓存，桌面永远显示 LinuxHub 默认图标。
        val stamp = "${source.name}-${source.length()}"
        val variant = if (systemDrawsShortcutBadge()) "-nobadge" else ""
        val target = File(outDir, "${id(entry)}-$stamp$variant.png")
        if (target.isFile && target.length() > 0 &&
            target.lastModified() >= source.lastModified()
        ) {
            return target
        }

        val base: Bitmap = when (source.extension.lowercase()) {
            "png" -> BitmapFactory.decodeFile(source.path) ?: return null
            "svg" -> {
                val tmp = File(outDir, "${id(entry)}.raster.png")
                if (!rasterizeSvg(source, tmp)) return null
                BitmapFactory.decodeFile(tmp.path) ?: return null
            }
            else -> return null
        }
        val composed = composeIcon(context, base)
        runCatching {
            target.outputStream().use { stream ->
                composed.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }.getOrElse { return null }
        return target.takeIf { it.length() > 0 }
    }

    /**
     * Android 17（API 37+）的 ColorOS 桌面会自己给固定快捷方式叠系统角标；
     * 我们再烧一枚 LinuxHub 圆标就会变成两个（真机截图确认）。
     * Android 13 桌面不叠，仍由我们自己补，保持原来的样子。
     */
    private fun systemDrawsShortcutBadge(): Boolean = Build.VERSION.SDK_INT >= 37

    /** 缩放到 192×192 方图；仅在系统不叠角标的版本上补我们的图标（34%）。 */
    private fun composeIcon(context: Context, base: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }

        // contain：非方形图标保持比例，四周留透明，不拉变形
        val scale = minOf(ICON_PX.toFloat() / base.width, ICON_PX.toFloat() / base.height)
        val w = base.width * scale
        val h = base.height * scale
        canvas.drawBitmap(
            base, null,
            RectF((ICON_PX - w) / 2f, (ICON_PX - h) / 2f, (ICON_PX + w) / 2f, (ICON_PX + h) / 2f),
            paint,
        )

        // 系统桌面自己会叠快捷方式角标，别叠第二枚。
        if (systemDrawsShortcutBadge()) return out

        val badgeSize = (ICON_PX * 0.34f).toInt()
        // 我们的图标：直接从 applicationInfo 取，避免两处图标不同步
        val badgeBitmap = runCatching {
            val drawable = context.applicationInfo.loadIcon(context.packageManager)
            Bitmap.createBitmap(badgeSize, badgeSize, Bitmap.Config.ARGB_8888).also { bmp ->
                drawable.setBounds(0, 0, badgeSize, badgeSize)
                drawable.draw(Canvas(bmp))
            }
        }.getOrNull() ?: return out

        val margin = (ICON_PX * 0.02f).toInt()
        val left = ICON_PX - badgeSize - margin
        val top = ICON_PX - badgeSize - margin
        val pad = (badgeSize * 0.12f)

        // 白底圆：深色图标上也能看出边界
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(
            left + badgeSize / 2f, top + badgeSize / 2f,
            badgeSize / 2f + pad, ring,
        )
        canvas.drawBitmap(
            badgeBitmap, null,
            Rect(left, top, left + badgeSize, top + badgeSize), paint,
        )
        return out
    }

    /**
     * ColorOS 把「固定到桌面」做成 oplus.permission.PIN_SHORTCUT 自定义门禁：
     * 系统 Launcher 的 AddItemActivity 会调用 PermissionProvider.getOplusShortcutState，
     * 返回 2（需要请求）时弹出「允许 / 仅本次允许 / 拒绝」。用户必须先在系统弹窗里
     * 点允许，系统才真正落图标。所以「已发起」只能说明系统弹窗已经出来，不能说
     * 图标已经固定。
     *
     * 我们这边能做的只有：把请求交出去、把真实状态如实告诉用户。系统是否弹窗、
     * 用户点没点允许，应用侧拿不到回调（ColorOS 没提供），不能假装成功。
     */
    fun requestPin(context: Context, entry: GuestGuiApps.Entry, iconPng: File?): PinResult {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return PinResult(false, tr(R.string.apps_pin_unsupported))
        }
        val intent = Intent(context, com.java.myapplication.GuestAppActivity::class.java).apply {
            action = com.java.myapplication.GuestAppActivity.ACTION_GUEST_APP
            data = android.net.Uri.parse(
                "linuxhub://guest/" + android.net.Uri.encode(entry.source.removeSuffix(".desktop")),
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            putExtra(EXTRA_GUEST_APP, entry.source)
        }
        val displayName = GuestGuiApps.displayName(context, entry)
        val builder = ShortcutInfoCompat.Builder(context, id(entry))
            .setShortLabel(displayName.take(40))
            .setLongLabel(displayName)
            .setIntent(intent)
        val bitmap = iconPng?.let { file ->
            runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull()
        } ?: runCatching {
            val drawable = context.applicationInfo.loadIcon(context.packageManager)
            Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888).also { bmp ->
                drawable.setBounds(0, 0, ICON_PX, ICON_PX)
                drawable.draw(Canvas(bmp))
            }
        }.getOrNull()
        bitmap?.let { builder.setIcon(IconCompat.createWithBitmap(it)) }
        return runCatching {
            val ok = ShortcutManagerCompat.requestPinShortcut(context, builder.build(), null)
            if (ok) {
                PinResult(true, tr(R.string.apps_pin_request_submitted))
            } else {
                // 部分 ColorOS/Launcher 会静默拒绝而不弹授权页；尝试打开系统的
                // 「创建桌面快捷方式」权限页，让用户手动开启后重试。
                val opened = runCatching {
                    val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = android.net.Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                PinResult(
                    false,
                    if (opened) tr(R.string.apps_pin_denied_opened_settings)
                    else tr(R.string.apps_pin_denied),
                )
            }
        }.getOrElse { PinResult(false, tr(R.string.apps_pin_failed, it.message ?: it.javaClass.simpleName)) }
    }

    private fun sha1(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        return digest.digest(value.toByteArray()).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
}
