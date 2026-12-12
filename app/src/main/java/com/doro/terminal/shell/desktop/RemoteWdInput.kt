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
     * 最后一次已知的指针位置。
     *
     * Wayland 里滚轮是投给「指针当前所在 surface」的。如果指针还没进过任何窗口
     * （刚连上、或者只在浏览器里滚了滚没动过鼠标），轴事件会被合成器丢掉，
     * 表现为「滚轮没反应，点了窗口一下才能滚」。所以发轴事件前先把指针按原位
     * 重投一次，保证它在正确的窗口上。
     */
    private var lastX = Float.NaN
    private var lastY = Float.NaN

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
                lastX = x
                lastY = y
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

        "axis" -> {
            /* 连续滚动轴（浏览器 wheel，含双指横滑）。别再用 button 4/5 伪造滚轮：
             * 那样横向滑动丢失、每个事件还发两次按键，GNOME 抽屉会"翻页又弹回"。
             * DOM 的 deltaY > 0 是向下滚，anland/mutter 的正方向是向上，所以要取反；
             * 换算沿用老滚轮那套刻度（一格 = 10 单位 / discrete ±1）。 */
            val dx = message.optDouble("dx", 0.0)
            val dy = message.optDouble("dy", 0.0)
            if (dx.isNaN() || dy.isNaN() || (dx == 0.0 && dy == 0.0)) {
                false
            } else {
                if (!lastX.isNaN() && !lastY.isNaN()) {
                    WdBridge.pointerMotion(lastX, lastY)
                }
                if (dy != 0.0) {
                    val value = (-dy / 10.0).coerceIn(-120.0, 120.0).toFloat()
                    WdBridge.pointerAxis(WdBridge.Input.AXIS_VERTICAL, value,
                        Math.round(-dy / 100.0).toInt())
                }
                if (dx != 0.0) {
                    val value = (dx / 10.0).coerceIn(-120.0, 120.0).toFloat()
                    WdBridge.pointerAxis(WdBridge.Input.AXIS_HORIZONTAL, value,
                        Math.round(dx / 100.0).toInt())
                }
                true
            }
        }

        "text" -> {
            /* 宿主电脑输入法组出来的文本（中文/日文/粘贴）。guest 那边是
             * meta-anland-input 的动态 keymap over­lay：任意 UTF-8 都能落进
             * 当前焦点窗口，和安卓软键盘走的是同一条通道。 */
            val text = message.optString("text")
            if (text.isEmpty()) {
                false
            } else {
                WdBridge.textInput(text.toByteArray(Charsets.UTF_8)) == 0
            }
        }

        "key" -> {
            /* 优先 ev.code（物理键位，和键盘布局无关）；老页面只发 key（字符），
             * 退回字符表。 */
            val code = evdevForCode(message.optString("code"))
                .takeIf { it != 0 }
                ?: evdevFor(message.optString("key"))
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

    /**
     * `KeyboardEvent.code` → evdev 码。发这个而不是字符：中文输入法开着的时候
     * `ev.key` 是 "Process"/"Unidentified"，而 `code` 永远是物理键位。
     */
    private val codeKeys = buildMap {
        val letters = mapOf(
            'A' to 30, 'B' to 48, 'C' to 46, 'D' to 32, 'E' to 18, 'F' to 33, 'G' to 34,
            'H' to 35, 'I' to 23, 'J' to 36, 'K' to 37, 'L' to 38, 'M' to 50, 'N' to 49,
            'O' to 24, 'P' to 25, 'Q' to 16, 'R' to 19, 'S' to 31, 'T' to 20, 'U' to 22,
            'V' to 47, 'W' to 17, 'X' to 45, 'Y' to 21, 'Z' to 44,
        )
        letters.forEach { (c, v) -> put("Key$c", v) }
        val digits = mapOf(
            '1' to 2, '2' to 3, '3' to 4, '4' to 5, '5' to 6,
            '6' to 7, '7' to 8, '8' to 9, '9' to 10, '0' to 11,
        )
        digits.forEach { (c, v) -> put("Digit$c", v) }
        put("Minus", 12); put("Equal", 13); put("Backspace", 14); put("Tab", 15)
        put("BracketLeft", 26); put("BracketRight", 27); put("Enter", 28)
        put("ControlLeft", 29); put("Semicolon", 39); put("Quote", 40)
        put("Backquote", 41); put("ShiftLeft", 42); put("Backslash", 43)
        put("Comma", 51); put("Period", 52); put("Slash", 53); put("ShiftRight", 54)
        put("NumpadMultiply", 55); put("AltLeft", 56); put("Space", 57); put("CapsLock", 58)
        (1..10).forEach { put("F$it", 58 + it) }
        put("NumLock", 69); put("ScrollLock", 70); put("Numpad7", 71); put("Numpad8", 72)
        put("Numpad9", 73); put("NumpadSubtract", 74); put("Numpad4", 75); put("Numpad5", 76)
        put("Numpad6", 77); put("NumpadAdd", 78); put("Numpad1", 79); put("Numpad2", 80)
        put("Numpad3", 81); put("Numpad0", 82); put("NumpadDecimal", 83)
        put("IntlBackslash", 86); put("F11", 87); put("F12", 88)
        put("NumpadEnter", 96); put("ControlRight", 97); put("NumpadDivide", 98)
        put("PrintScreen", 99); put("AltRight", 100); put("Home", 102); put("ArrowUp", 103)
        put("PageUp", 104); put("ArrowLeft", 105); put("ArrowRight", 106); put("End", 107)
        put("ArrowDown", 108); put("PageDown", 109); put("Insert", 110); put("Delete", 111)
        put("AudioVolumeMute", 113); put("AudioVolumeDown", 114); put("AudioVolumeUp", 115)
        put("Pause", 119); put("MetaLeft", 125); put("MetaRight", 126); put("ContextMenu", 127)
    }

    private fun evdevForCode(code: String): Int {
        if (code.isEmpty()) return 0
        codeKeys[code]?.let { return it }
        if (code.length == 4 && code.startsWith("Key")) {
            return codeKeys["Key${code[3].uppercaseChar()}"] ?: 0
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
