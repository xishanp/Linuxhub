package com.doro.terminal.shell.desktop

import com.doro.terminal.shell.wd.WdBridge
import org.json.JSONObject

/**
 * 远程输入：宿主进程直接把事件投进 anland 的 ABS / BTN / KEY 通道。
 *
 * 这条路以前是 guest 里的 `doro-x11-input`（python + XTest）在做的。WD 这棵树里
 * 没有 X server，那个进程一启动就 `cannot open X11 display`，远程就变成只能看
 * 不能点。现在浏览器发来的 JSON 在宿主侧解析，映射成和本地触控板完全相同的事件
 * 通道（[WdBridge.pointerMotion] / [pointerButton] / [pointerAxis] / [key]），
 * 不再依赖 guest 里的任何注入器。
 */
internal object RemoteWdInput {

    /**
     * 返回 false 表示这条消息不是输入事件，或者键位没映射上。
     *
     * 浏览器给的是**视频帧坐标**（`frameW × frameH`），可 guest 的桌面缓冲可能是
     * 另一个尺寸（比如桌面 2400×1080、编码压到 1600×900）。不换算的话指针横坐标
     * 一过 1600 就被夹住，表现就是"鼠标到一半就到底"。
     */
    fun inject(
        message: JSONObject,
        desktopWidth: Int,
        desktopHeight: Int,
        frameWidth: Int,
        frameHeight: Int,
    ): Boolean = when (message.optString("type")) {
        "move" -> {
            val rawX = message.optDouble("x", Double.NaN)
            val rawY = message.optDouble("y", Double.NaN)
            if (rawX.isNaN() || rawY.isNaN()) {
                false
            } else {
                val x = scaleTo(rawX, frameWidth, desktopWidth)
                val y = scaleTo(rawY, frameHeight, desktopHeight)
                WdBridge.pointerMotion(x, y)
                true
            }
        }

        "button" -> {
            // 前端沿用 X11 的编号：1 左、2 中、3 右、4/5 滚轮上下。
            when (val button = message.optInt("button", 0)) {
                4, 5 -> {
                    val units = if (button == 4) 1f else -1f
                    WdBridge.pointerAxis(WdBridge.Input.AXIS_VERTICAL, units * 10f, if (button == 4) 1 else -1)
                    true
                }
                1, 2, 3 -> {
                    val evdev = when (button) {
                        1 -> WdBridge.Input.BTN_LEFT
                        2 -> WdBridge.Input.BTN_MIDDLE
                        else -> WdBridge.Input.BTN_RIGHT
                    }
                    WdBridge.pointerButton(evdev, message.optBoolean("pressed"))
                    true
                }
                else -> false
            }
        }

        "key" -> {
            val code = evdevFor(message.optString("key"))
            if (code == 0) {
                false
            } else {
                val action = if (message.optBoolean("pressed")) {
                    WdBridge.Input.ACTION_DOWN
                } else {
                    WdBridge.Input.ACTION_UP
                }
                WdBridge.key(action, code)
                true
            }
        }

        else -> false
    }

    private fun scaleTo(value: Double, from: Int, to: Int): Float {
        if (from <= 0 || to <= 0 || from == to) return value.toFloat()
        return (value * to / from).toFloat()
    }

    /**
     * DOM `KeyboardEvent.key` → Linux evdev 码。
     *
     * 前端传的是 `ev.key`（字符或 `ArrowLeft` 这类名字），而 anland 的 KEY 事件只
     * 认 evdev 码，字符最终由 guest 的 keymap 决定。带 Shift 的符号映射到同一个
     * 基础键（`!` 与 `1` 都是 evdev 2），因为 Shift 本身是独立的一次按键。
     */
    private fun evdevFor(key: String): Int {
        if (key.isEmpty()) return 0
        namedKeys[key]?.let { return it }
        if (key.length == 1) {
            return characterKeys[key.lowercase().first()] ?: 0
        }
        return 0
    }

    private val namedKeys = mapOf(
        "Enter" to 28,
        "Escape" to 1,
        "Backspace" to 14,
        "Tab" to 15,
        " " to 57,
        "CapsLock" to 58,
        "Shift" to 42,
        "Control" to 29,
        "Alt" to 56,
        "Meta" to 125,
        "Delete" to 111,
        "Insert" to 110,
        "Home" to 102,
        "End" to 107,
        "PageUp" to 104,
        "PageDown" to 109,
        "ArrowLeft" to 105,
        "ArrowUp" to 103,
        "ArrowRight" to 106,
        "ArrowDown" to 108,
        "F1" to 59,
        "F2" to 60,
        "F3" to 61,
        "F4" to 62,
        "F5" to 63,
        "F6" to 64,
        "F7" to 65,
        "F8" to 66,
        "F9" to 67,
        "F10" to 68,
        "F11" to 87,
        "F12" to 88,
    )

    private val characterKeys = buildMap {
        "qwertyuiop".forEachIndexed { i, c -> put(c, 16 + i) }
        "asdfghjkl".forEachIndexed { i, c -> put(c, 30 + i) }
        "zxcvbnm".forEachIndexed { i, c -> put(c, 44 + i) }
        "1234567890".forEachIndexed { i, c -> put(c, 2 + i) }
        put('-', 12); put('=', 13)
        put('[', 26); put(']', 27)
        put(';', 39); put('\'', 40); put('`', 41); put('\\', 43)
        put(',', 51); put('.', 52); put('/', 53)
        // Shift 后的符号回到同一个基础键
        put('!', 2); put('@', 3); put('#', 4); put('$', 5); put('%', 6)
        put('^', 7); put('&', 8); put('*', 9); put('(', 10); put(')', 11)
        put('_', 12); put('+', 13); put('{', 26); put('}', 27)
        put(':', 39); put('"', 40); put('~', 41); put('|', 43)
        put('<', 51); put('>', 52); put('?', 53)
    }
}
