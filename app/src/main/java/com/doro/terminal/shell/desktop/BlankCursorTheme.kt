package com.doro.terminal.shell.desktop

import android.content.Context
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 生成一个「全透明」的 Xcursor 主题。
 *
 * 为什么需要它：远程时我们希望光标由**浏览器本地**画（操作系统真光标，零延迟），
 * 那么 guest 就不能再画一个，否则就是两个光标。mutter 的指针形状来自光标主题，
 * 所以给一个同样尺寸、但像素全透明的主题，就等于「让 guest 别画光标」。
 *
 * 生成的是标准 Xcursor 单图格式：magic `Xcur` + 16 字节头 + 一张 TOC + 一个
 * image chunk。24×24、ARGB 全 0。
 */
internal object BlankCursorTheme {

    const val THEME_NAME = "husk-blank"
    private const val SIZE = 24

    private val CURSOR_NAMES = listOf(
        "left_ptr", "default", "arrow", "top_left_arrow", "hand1", "hand2", "pointer",
        "xterm", "text", "crosshair", "move", "fleur", "wait", "watch", "progress",
        "help", "not-allowed", "all-scroll", "ew-resize", "ns-resize", "nwse-resize",
        "nesw-resize", "sb_v_double_arrow", "sb_h_double_arrow", "openhand",
        "closedhand", "grabbing", "zoom-in", "zoom-out",
    )

    fun ensure(context: Context): Boolean = runCatching {
        val paths = ContainerPaths(context)
        val user = AndroidAppsToDesktop.username(context) ?: return false
        val root = File(paths.rootfsDir, "home/$user/.icons/$THEME_NAME")
        val cursors = File(root, "cursors")
        cursors.mkdirs()
        val index = File(root, "index.theme")
        val body = "[Icon Theme]\nName=Husk Blank\nComment=Transparent cursor used while a remote viewer owns the pointer\n"
        if (!index.isFile || index.readText() != body) index.writeText(body)
        val blob = xcursor(SIZE)
        for (name in CURSOR_NAMES) {
            val target = File(cursors, name)
            if (!target.isFile || target.length() != blob.size.toLong()) {
                target.writeBytes(blob)
            }
        }
        shareWithGuest(root)
        shareWithGuest(cursors)
        index.setReadable(true, false)
        for (name in CURSOR_NAMES) File(cursors, name).setReadable(true, false)
        true
    }.getOrDefault(false)

    private fun shareWithGuest(dir: File) {
        dir.setReadable(true, false)
        dir.setExecutable(true, false)
    }

    /** 24×24 全透明、单帧、nominal size = 24。 */
    private fun xcursor(size: Int): ByteArray {
        val pixels = size * size * 4
        val total = 16 + 12 + 36 + pixels
        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        // 文件头
        buffer.put('X'.code.toByte())
        buffer.put('c'.code.toByte())
        buffer.put('u'.code.toByte())
        buffer.put('r'.code.toByte())
        buffer.putInt(16)          // header size
        buffer.putInt(0x00010000)  // version
        buffer.putInt(1)           // ntoc
        // TOC: image chunk
        buffer.putInt(0xfffd0002.toInt())
        buffer.putInt(size)        // subtype = nominal size
        buffer.putInt(28)          // chunk position
        // image chunk
        buffer.putInt(36)          // chunk header size
        buffer.putInt(0xfffd0002.toInt())
        buffer.putInt(size)
        buffer.putInt(1)           // chunk version
        buffer.putInt(size)        // width
        buffer.putInt(size)        // height
        buffer.putInt(0)           // xhot
        buffer.putInt(0)           // yhot
        buffer.putInt(0)           // delay
        buffer.put(ByteArray(pixels))  // 全 0 = 完全透明
        return buffer.array()
    }
}
