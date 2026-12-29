package com.doro.terminal.shell.wd

/**
 * 输入法交上来的文本里如果夹着换行，不能当普通文字塞进 guest：
 * Wayland/Gtk 表单、TUI 菜单认的是真正的 `KEY_ENTER`（evdev 28）键事件，
 * 不是文本通道里的 '\n'。这里把一整个字符串按换行拆成「文字段 / 回车」
 * 两种顺序片段；CRLF 只算一次回车，单独的 CR、LF 也各算一次。
 */
internal data class WdEnterSegment(
    val text: String?,
    val enter: Boolean = false,
)

internal object WdEnterText {
    fun hasEnter(text: CharSequence): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c == '\r' || c == '\n') return true
        }
        return false
    }

    fun split(text: String): List<WdEnterSegment> {
        val out = ArrayList<WdEnterSegment>()
        val buf = StringBuilder()
        var i = 0
        while (i < text.length) {
            when (val c = text[i]) {
                '\r' -> {
                    if (buf.isNotEmpty()) {
                        out += WdEnterSegment(buf.toString())
                        buf.setLength(0)
                    }
                    out += WdEnterSegment(null, enter = true)
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                }
                '\n' -> {
                    if (buf.isNotEmpty()) {
                        out += WdEnterSegment(buf.toString())
                        buf.setLength(0)
                    }
                    out += WdEnterSegment(null, enter = true)
                }
                else -> buf.append(c)
            }
            i++
        }
        if (buf.isNotEmpty()) out += WdEnterSegment(buf.toString())
        return out
    }
}
