package com.doro.terminal.shell.apps

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File
import java.security.MessageDigest

/**
 * 实验室 · 「deb 应用上桌面」的快捷方式。
 *
 * 三件事，各管一段：
 * 1. **找图标**：`.desktop` 里只有 `Icon=<名字>`，不是路径。按 hicolor/Adwaita 的常见
 *    尺寸逐个试 `apps/<名字>.{png,svg}`，最后试 `usr/share/pixmaps`。
 * 2. **出 192×192 带角标的图**：Android 解不了 SVG，所以 SVG 交给 guest 里已经装着的
 *    librsvg（`rsvg-convert`）转成 PNG；角标（我们自己的图标）由 App 侧画到右下角，
 *    烧进位图，不指望桌面帮我们叠。
 * 3. **请求固定到桌面**：我们不是 launcher，唯一合规做法是
 *    `ShortcutManagerCompat.requestPinShortcut()` —— 系统会弹一次确认，用户点了才落。
 *
 * 失败一律带原因回去，不装作成功。
 */
internal object GuestAppShortcuts {

    /** 快捷方式点开时带给 MainActivity 的参数：目标 `.desktop` 的文件名。 */
    const val EXTRA_GUEST_APP = "com.doro.terminal.shell.extra.GUEST_APP"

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
        val exts = listOf("png", "svg")
        for (theme in themes) {
            for (size in sizes) {
                for (ext in exts) {
                    val f = File(paths.rootfsDir, "usr/share/icons/$theme/$size/apps/$raw.$ext")
                    if (f.isFile) return f
                }
            }
        }
        for (ext in exts) {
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
        val source = findIconFile(context, entry) ?: return null
        val outDir = File(context.filesDir, "shortcuts").apply { mkdirs() }
        val target = File(outDir, "${id(entry)}.png")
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
        val composed = badge(context, base)
        runCatching {
            target.outputStream().use { stream ->
                composed.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }.getOrElse { return null }
        return target.takeIf { it.length() > 0 }
    }

    /** 缩放到 192×192 方图，右下角叠我们的图标（34%），外圈补一道白底。 */
    private fun badge(context: Context, base: Bitmap): Bitmap {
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
     * 请求固定到桌面。返回 ok=true 只表示"请求已交给系统"，用户是否点了确认
     * 我们看不到（要看到得再收一个回调广播）；所以文案只说"已发起到桌面"。
     */
    fun requestPin(context: Context, entry: GuestGuiApps.Entry, iconPng: File?): PinResult {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return PinResult(false, "这个桌面不支持固定快捷方式（可以用长按应用图标的方式）")
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return PinResult(false, "找不到主界面入口")
        val intent = Intent(launch).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_GUEST_APP, entry.source)
        }
        val builder = ShortcutInfoCompat.Builder(context, id(entry))
            .setShortLabel(entry.name.take(40))
            .setLongLabel(entry.name)
            .setIntent(intent)
        iconPng?.let { file ->
            val bitmap = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull()
            if (bitmap != null) builder.setIcon(IconCompat.createWithBitmap(bitmap))
        }
        return runCatching {
            val ok = ShortcutManagerCompat.requestPinShortcut(context, builder.build(), null)
            if (ok) PinResult(true, "已发起到桌面，等系统弹窗点「添加」")
            else PinResult(false, "系统拒绝了固定请求")
        }.getOrElse { PinResult(false, "发起失败：${it.message}") }
    }

    private fun sha1(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        return digest.digest(value.toByteArray()).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }
}
