package com.doro.terminal.shell.wd

/**
 * 键盘条上 Shift / Ctrl / Alt 的**锁存状态**。
 *
 * 为什么要有全局对象：这三个锁以前只活在 `X11Screens` 的一个 Compose 局部变量里，
 * 也只有键条自己的 8 个键会读它。于是「点亮 Ctrl 再用输入法打 C」根本不可能 ——
 * 输入法那条路（`WdIme.commitText` → `WdBridge.textInput`）是纯文本通道，压根
 * 不知道有锁。放在这里，键条、输入法、硬件键盘三条路共享同一份状态。
 *
 * 语义：**锁 = 下一次发送的修饰键包在外层**，不是"按住"。所以 Ctrl+C 出去的是
 * Ctrl↓ C↓ C↑ Ctrl↑，与真实键盘一致，也不会留下卡住的修饰键。
 */
internal object WdModLocks {

    private const val TAG = "LinuxHubLocks"

    // 每次变化都打一行日志：排查"点了 Ctrl 但没生效"时，先看这里到底有没有变。
    @Volatile
    var shift: Boolean = false
        set(value) {
            field = value
            android.util.Log.i(TAG, "shift=$value")
        }

    @Volatile
    var ctrl: Boolean = false
        set(value) {
            field = value
            android.util.Log.i(TAG, "ctrl=$value")
        }

    @Volatile
    var alt: Boolean = false
        set(value) {
            field = value
            android.util.Log.i(TAG, "alt=$value")
        }

    val any: Boolean get() = shift || ctrl || alt

    /**
     * 键条选中态的同步回调。
     *
     * 修饰键锁现在是一次性的：发出一次组合键（键条按键或输入法文本）后锁自动
     * 弹起。输入法那条路在后台线程，所以回调里切主线程再更新 Compose 状态。
     */
    @Volatile
    var onChanged: (() -> Unit)? = null

    /** 收起键条 / 离开桌面 / 组合键发完后清掉，否则修饰键会一直粘在后面的输入上。 */
    fun clear() {
        val wasLatched = any
        shift = false
        ctrl = false
        alt = false
        if (!wasLatched) return
        val callback = onChanged ?: return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            callback()
        } else {
            android.os.Handler(android.os.Looper.getMainLooper()).post(callback)
        }
    }

    /**
     * 文本 → 真键事件序列。
     *
     * 只在**有锁**时启用：锁着 Ctrl 打 "c"，就必须走键码通道才能变成 Ctrl+C；
     * 纯文本通道表达不了修饰键。返回 null 表示这段文本没法这样表达（中文等
     * 非 ASCII —— anland 的 KEY 事件没有 unicode 字段，这个绕不过去），
     * 调用方退回文本通道。
     */
    fun strokes(text: String): List<DesktopKeys.Stroke>? {
        if (text.isEmpty()) return null
        val out = ArrayList<DesktopKeys.Stroke>(text.length * 4)
        for (c in text) {
            val hit = ASCII[c] ?: return null
            // 必须用 evdev 版本：调用方 `WdIme.emitStrokes` → `WdKeyInput.sendRaw`
            // 是"键码即 evdev"的直发路径。用 Android 键码版本会把 Ctrl 发成 evdev 113。
            out += DesktopKeys.sequenceEvdev(
                keyCodeEvdev = hit.first,
                shift = shift || hit.second,
                ctrl = ctrl,
                alt = alt,
            )
        }
        return out
    }

    /** 与 qwerty 物理排布一致：a=30 … z=44。 */
    private val EVDEV_LETTERS = intArrayOf(
        30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50,
        49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44,
    )

    /**
     * 可见 ASCII → (evdev 码, 是否本就需要 Shift)。
     * evdev 值与 [KeyCodeMapper] / 内核 input-event-codes.h 一致。
     */
    private val ASCII: Map<Char, Pair<Int, Boolean>> = buildMap {
        // 字母
        "abcdefghijklmnopqrstuvwxyz".forEachIndexed { i, c ->
            put(c, EVDEV_LETTERS[i] to false)
        }
        // 数字行：1..0
        "1234567890".forEachIndexed { i, c -> put(c, (2 + i) to false) }
        // 不按 Shift 的符号
        put(' ', 57 to false)
        put('-', 12 to false)
        put('=', 13 to false)
        put('[', 26 to false)
        put(']', 27 to false)
        put('\\', 43 to false)
        put(';', 39 to false)
        put('\'', 40 to false)
        put(',', 51 to false)
        put('.', 52 to false)
        put('/', 53 to false)
        put('`', 41 to false)
        // 需要 Shift 的符号
        put('!', 2 to true)
        put('@', 3 to true)
        put('#', 4 to true)
        put('$', 5 to true)
        put('%', 6 to true)
        put('^', 7 to true)
        put('&', 8 to true)
        put('*', 9 to true)
        put('(', 10 to true)
        put(')', 11 to true)
        put('_', 12 to true)
        put('+', 13 to true)
        put('{', 26 to true)
        put('}', 27 to true)
        put('|', 43 to true)
        put(':', 39 to true)
        put('"', 40 to true)
        put('<', 51 to true)
        put('>', 52 to true)
        put('?', 53 to true)
        put('~', 41 to true)
    }
}
