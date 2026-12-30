package com.doro.terminal.shell.wd

import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent as AndroidKeyEvent

/**
 * 键盘：照抄 X11（Lorie / Termux:X11）`InputEventSender.sendKeyEvent` 的判定顺序，
 * 只把 `mInjector.sendKeyEvent(scancode, keyCode, pressed)` 换成 anland 的 KEY 通道。
 *
 * 独立成对象的原因：键盘不能挂在 SurfaceView 的生命周期上——桌面还在"等待首帧"时
 * SurfaceView 没建好，sink 就是空的，按键全部丢掉（现场实测）。
 */
internal object WdKeyInput {

    private const val TAG = "LinuxHubWD"

    /* ── 键盘：逐行照 X11（Lorie / Termux:X11）`InputEventSender.sendKeyEvent` ──
     *
     * 上游原文（InputEventSender.java 同名方法）按顺序做这几件事：
     *   1. FLAG_CANCELED → 直接吃掉，不再发送
     *   2. ACTION_MULTIPLE → sendTextEvent(...)（软键盘的文本通道）
     *   3. 按 preferScancodes / 修饰键 决定走 text-event 还是 key-event
     *   4. 老键盘的 @ # * + 特例（SHIFT + 数字键）
     *   5. 吞掉 Android 的自动重复（repeatCount > 0 且已在 mPressedKeys）
     *   6. 记录 mPressedKeys，再 sendKeyEvent(scancode, keyCode, pressed)
     *
     * 我们只有 anland 协议：`protocol.h` 的 KEY 事件只有 keycode + state，
     * **没有 unicode 字段**，所以文本通道不存在，等价于上游 preferScancodes = true
     * ——这也正是 anland-termux 的做法：grab /dev/input 后把 evdev 码原样转出去，
     * 字符由 guest 的 keymap 决定。
     *
     * 因此这里唯一替换的一行是：
     *   mInjector.sendKeyEvent(scancode, keyCode, pressed)
     *     → runtime.keyEvdev(action, scancode)
     * 其余判定顺序、字段名、重复过滤、修饰键清理全部照抄。
     */
    private val preferScancodes = true
    private val mPressedTextKeys = java.util.TreeSet<Int>()
    private val mPressedKeys = java.util.TreeSet<Int>()

    private val MODIFIER_KEYS = arrayOf(
        intArrayOf(
            AndroidKeyEvent.META_SHIFT_ON,
            AndroidKeyEvent.KEYCODE_SHIFT_LEFT,
            AndroidKeyEvent.KEYCODE_SHIFT_RIGHT,
        ),
        intArrayOf(
            AndroidKeyEvent.META_CTRL_ON,
            AndroidKeyEvent.KEYCODE_CTRL_LEFT,
            AndroidKeyEvent.KEYCODE_CTRL_RIGHT,
        ),
        intArrayOf(
            AndroidKeyEvent.META_ALT_ON,
            AndroidKeyEvent.KEYCODE_ALT_LEFT,
            AndroidKeyEvent.KEYCODE_ALT_RIGHT,
        ),
        intArrayOf(
            AndroidKeyEvent.META_META_ON,
            AndroidKeyEvent.KEYCODE_META_LEFT,
            AndroidKeyEvent.KEYCODE_META_RIGHT,
        ),
    )

    /**
     * 上游 `InputEventSender.releaseStuckModifiers(int eventMetaState)` 原样照搬：
     * 键抬起被系统吞掉（例如 Alt+Tab 切走再回来）时会留下"卡住的修饰键"，
     * 每次真实（deviceId >= 0）运动事件的开始都要清一次。
     */
    fun releaseStuckModifiers(runtime: WdRuntime, eventMetaState: Int) {
        for (mod in MODIFIER_KEYS) {
            if ((eventMetaState and mod[0]) == 0) {
                for (i in 1 until mod.size) {
                    if (mPressedKeys.remove(mod[i])) injectKey(runtime, mod[i], false)
                }
            }
        }
    }

    /** Android KeyEvent → Linux evdev keycode（anland KEY 事件要的就是 evdev 码）。 */
    private fun evdevKeyCode(e: android.view.KeyEvent): Int {
        val scan = e.scanCode
        if (scan > 0) return scan
        return keyCodeToEvdev(e.keyCode)
    }

    private fun keyCodeToEvdev(kc: Int): Int = when (kc) {
        AndroidKeyEvent.KEYCODE_0 -> 11
        AndroidKeyEvent.KEYCODE_1 -> 2
        AndroidKeyEvent.KEYCODE_2 -> 3
        AndroidKeyEvent.KEYCODE_3 -> 4
        AndroidKeyEvent.KEYCODE_4 -> 5
        AndroidKeyEvent.KEYCODE_5 -> 6
        AndroidKeyEvent.KEYCODE_6 -> 7
        AndroidKeyEvent.KEYCODE_7 -> 8
        AndroidKeyEvent.KEYCODE_8 -> 9
        AndroidKeyEvent.KEYCODE_9 -> 10
        AndroidKeyEvent.KEYCODE_A -> 30
        AndroidKeyEvent.KEYCODE_B -> 48
        AndroidKeyEvent.KEYCODE_C -> 46
        AndroidKeyEvent.KEYCODE_D -> 32
        AndroidKeyEvent.KEYCODE_E -> 18
        AndroidKeyEvent.KEYCODE_F -> 33
        AndroidKeyEvent.KEYCODE_G -> 34
        AndroidKeyEvent.KEYCODE_H -> 35
        AndroidKeyEvent.KEYCODE_I -> 23
        AndroidKeyEvent.KEYCODE_J -> 36
        AndroidKeyEvent.KEYCODE_K -> 37
        AndroidKeyEvent.KEYCODE_L -> 38
        AndroidKeyEvent.KEYCODE_M -> 50
        AndroidKeyEvent.KEYCODE_N -> 49
        AndroidKeyEvent.KEYCODE_O -> 24
        AndroidKeyEvent.KEYCODE_P -> 25
        AndroidKeyEvent.KEYCODE_Q -> 16
        AndroidKeyEvent.KEYCODE_R -> 19
        AndroidKeyEvent.KEYCODE_S -> 31
        AndroidKeyEvent.KEYCODE_T -> 20
        AndroidKeyEvent.KEYCODE_U -> 22
        AndroidKeyEvent.KEYCODE_V -> 47
        AndroidKeyEvent.KEYCODE_W -> 17
        AndroidKeyEvent.KEYCODE_X -> 45
        AndroidKeyEvent.KEYCODE_Y -> 21
        AndroidKeyEvent.KEYCODE_Z -> 44
        AndroidKeyEvent.KEYCODE_F1 -> 59
        AndroidKeyEvent.KEYCODE_F2 -> 60
        AndroidKeyEvent.KEYCODE_F3 -> 61
        AndroidKeyEvent.KEYCODE_F4 -> 62
        AndroidKeyEvent.KEYCODE_F5 -> 63
        AndroidKeyEvent.KEYCODE_F6 -> 64
        AndroidKeyEvent.KEYCODE_F7 -> 65
        AndroidKeyEvent.KEYCODE_F8 -> 66
        AndroidKeyEvent.KEYCODE_F9 -> 67
        AndroidKeyEvent.KEYCODE_DEL -> 14
        AndroidKeyEvent.KEYCODE_F10 -> 68
        AndroidKeyEvent.KEYCODE_F11 -> 87
        AndroidKeyEvent.KEYCODE_F12 -> 88
        AndroidKeyEvent.KEYCODE_TAB -> 15
        AndroidKeyEvent.KEYCODE_BACK -> 158
        AndroidKeyEvent.KEYCODE_MENU -> 139
        AndroidKeyEvent.KEYCODE_STAR -> 9
        AndroidKeyEvent.KEYCODE_COMMA -> 51
        AndroidKeyEvent.KEYCODE_ENTER -> 28
        AndroidKeyEvent.KEYCODE_GRAVE -> 41
        AndroidKeyEvent.KEYCODE_MINUS -> 12
        AndroidKeyEvent.KEYCODE_POUND -> 4
        AndroidKeyEvent.KEYCODE_SLASH -> 53
        AndroidKeyEvent.KEYCODE_SPACE -> 57
        AndroidKeyEvent.KEYCODE_SYSRQ -> 99
        AndroidKeyEvent.KEYCODE_EQUALS -> 13
        AndroidKeyEvent.KEYCODE_ESCAPE -> 1
        AndroidKeyEvent.KEYCODE_INSERT -> 110
        AndroidKeyEvent.KEYCODE_PERIOD -> 52
        AndroidKeyEvent.KEYCODE_DPAD_UP -> 103
        AndroidKeyEvent.KEYCODE_PAGE_UP -> 104
        AndroidKeyEvent.KEYCODE_ALT_LEFT -> 56
        AndroidKeyEvent.KEYCODE_MOVE_END -> 107
        AndroidKeyEvent.KEYCODE_NUMPAD_0 -> 82
        AndroidKeyEvent.KEYCODE_NUMPAD_1 -> 79
        AndroidKeyEvent.KEYCODE_NUMPAD_2 -> 80
        AndroidKeyEvent.KEYCODE_NUMPAD_3 -> 81
        AndroidKeyEvent.KEYCODE_NUMPAD_4 -> 75
        AndroidKeyEvent.KEYCODE_NUMPAD_5 -> 76
        AndroidKeyEvent.KEYCODE_NUMPAD_6 -> 77
        AndroidKeyEvent.KEYCODE_NUMPAD_7 -> 71
        AndroidKeyEvent.KEYCODE_NUMPAD_8 -> 72
        AndroidKeyEvent.KEYCODE_NUMPAD_9 -> 73
        AndroidKeyEvent.KEYCODE_NUM_LOCK -> 69
        AndroidKeyEvent.KEYCODE_ALT_RIGHT -> 100
        AndroidKeyEvent.KEYCODE_BACKSLASH -> 43
        AndroidKeyEvent.KEYCODE_CAPS_LOCK -> 58
        AndroidKeyEvent.KEYCODE_CTRL_LEFT -> 29
        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> 108
        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> 105
        AndroidKeyEvent.KEYCODE_META_LEFT -> 125
        AndroidKeyEvent.KEYCODE_MOVE_HOME -> 102
        AndroidKeyEvent.KEYCODE_PAGE_DOWN -> 109
        AndroidKeyEvent.KEYCODE_SEMICOLON -> 39
        AndroidKeyEvent.KEYCODE_APOSTROPHE -> 40
        AndroidKeyEvent.KEYCODE_CTRL_RIGHT -> 97
        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> 106
        AndroidKeyEvent.KEYCODE_META_RIGHT -> 126
        AndroidKeyEvent.KEYCODE_NUMPAD_ADD -> 78
        AndroidKeyEvent.KEYCODE_NUMPAD_DOT -> 83
        AndroidKeyEvent.KEYCODE_SHIFT_LEFT -> 42
        AndroidKeyEvent.KEYCODE_FORWARD_DEL -> 111
        AndroidKeyEvent.KEYCODE_SCROLL_LOCK -> 70
        AndroidKeyEvent.KEYCODE_SHIFT_RIGHT -> 54
        AndroidKeyEvent.KEYCODE_LEFT_BRACKET -> 26
        AndroidKeyEvent.KEYCODE_NUMPAD_COMMA -> 83
        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> 96
        AndroidKeyEvent.KEYCODE_NUMPAD_DIVIDE -> 98
        AndroidKeyEvent.KEYCODE_RIGHT_BRACKET -> 27
        AndroidKeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 55
        AndroidKeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 74
        else -> 0
    }

    /** 对应上游 `mInjector.sendKeyEvent(scancode, keyCode, pressed)`（此处 keyCode 即 evdev 码）。 */
    private fun injectKey(runtime: WdRuntime, keyCode: Int, pressed: Boolean): Boolean {
        val scancode = keyCodeToEvdev(keyCode)
        if (scancode <= 0) return false
        Log.i(TAG, "key evdev=$scancode down=$pressed")
        runtime.keyEvdev(
            if (pressed) WdBridge.Input.ACTION_DOWN else WdBridge.Input.ACTION_UP,
            scancode,
        )
        return true
    }

    /**
     * 直发：**跳过所有"要不要交给输入法"的守卫**，直接把一条键码送进 guest。
     *
     * 专供"键条修饰键 + 软键盘字符"这条组合路径（`WdIme` 里已把字符反查成键码）。
     * 为什么必须绕开守卫：那条守卫的判据是"软键盘开着 + 可打印字符 → 交给输入法"，
     * 而这里软键盘恰恰就是开着的（错误的前提），于是字母会被它吞掉，只剩修饰键
     * 发出去 —— 表现就是"点 Ctrl 再按 c 只有 c，没有 ^C"。
     */
    fun sendRaw(runtime: WdRuntime, keyCode: Int, pressed: Boolean) {
        if (keyCode <= 0) return
        Log.i(TAG, "raw evdev=$keyCode down=$pressed")
        runtime.keyEvdev(
            if (pressed) WdBridge.Input.ACTION_DOWN else WdBridge.Input.ACTION_UP,
            keyCode,
        )
    }

    /**
     * 软键盘 / 输入法的回车统一出口。
     *
     * 固定发 Linux `KEY_ENTER`（evdev 28）的完整 down/up，不经过
     * [WdIme.composing]、文本 diff 或 `commitText("\\n")` 那条文本通道：
     * 那些路径会把回车吞成组字结束或文字换行，TUI 菜单和网页表单收不到键事件。
     */
    fun sendEnter(runtime: WdRuntime) {
        sendRawSequenced(runtime, 28, true)
        sendRawSequenced(runtime, 28, false)
    }

    /* ── 按键串行 + down→up 最小间隔 ─────────────────────────────────────
     *
     * 实测（完整桌面，TUI 探针）：硬件/ADB 回车 down→up 有 4–5ms 间隔，pty 收到 0d；
     * 软键盘回车是同一毫秒把 DOWN 和 UP 都发过来，guest 侧把这对当成一批吞掉，
     * pty 什么都收不到 —— 表现就是终端回车不灵、TUI 菜单选了项按回车不确认。
     * 硬件正常、软键盘坏，差别只有这个间隔。
     *
     * 这里用单线程队列串行发，并在同一把键的 UP 来得太快时补足间隔：
     * 既保证顺序不亂，也让软键盘/键条的回车与硬件等价。最多多等 12ms，无感。
     */
    private const val MIN_KEY_GAP_MS = 12L
    private val keyWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "husk-key-seq").apply { isDaemon = true }
    }
    private val lastDownAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    fun sendRawSequenced(runtime: WdRuntime, keyCode: Int, pressed: Boolean) {
        if (keyCode <= 0) return
        keyWorker.execute {
            if (pressed) {
                lastDownAt[keyCode] = SystemClock.elapsedRealtime()
            } else {
                val downAt = lastDownAt.remove(keyCode)
                if (downAt != null) {
                    val wait = MIN_KEY_GAP_MS - (SystemClock.elapsedRealtime() - downAt)
                    if (wait > 0) runCatching { Thread.sleep(wait) }
                }
            }
            sendRaw(runtime, keyCode, pressed)
        }
    }

    /**
     * 由输入法桥（`WdIme`）调用：一条 KeyEvent 直接按 evdev 发出，**不经任何守卫**。
     *
     * 守卫里那条"软键盘开着 + 可打印字符 → 交给输入法"对软键盘本身就是错的前提
     * （键就是从软键盘来的），所以控制键/带修饰键的键事件必须走这条。
     */
    fun sendRawEvent(runtime: WdRuntime, e: android.view.KeyEvent): Boolean {
        val scancode = evdevKeyCode(e)
        if (scancode <= 0) return false
        val pressed = e.action == AndroidKeyEvent.ACTION_DOWN
        Log.i(TAG, "raw-event evdev=$scancode android=${e.keyCode} down=$pressed")
        // 走串行队列：软键盘 ENTER / 方向键等的 down/up 常在同一毫秒到达（见上）。
        sendRawSequenced(runtime, scancode, pressed)
        return true
    }

    fun send(runtime: WdRuntime, e: android.view.KeyEvent): Boolean {
        val keyCode = e.keyCode
        val pressed = e.action == AndroidKeyEvent.ACTION_DOWN

        if ((e.flags and AndroidKeyEvent.FLAG_CANCELED) == AndroidKeyEvent.FLAG_CANCELED) {
            // 用 Log.i 而不是 Log.d：ColorOS 会丢弃 debug 级日志，排查时看不见。
            Log.i(TAG, "FLAG_CANCELED key ignored: $e")
            return true
        }

        // 上游 ACTION_MULTIPLE → sendTextEvent(UTF_8)。anland 协议没有文本通道
        // （keycode 之外无 unicode），与 preferScancodes = true 分支等价：不发送。
        if (e.action == AndroidKeyEvent.ACTION_MULTIPLE) return true

        /* ── 输入法优先：与远程桌面 web 客户端同一套语义（index.html 的 sendKey） ──
         *
         * 1) 组字中（拼音/候选）一个键都不许进 guest —— 那边也是
         *    `if (ev.isComposing || keyCode === 229) return;`
         * 2) 可打印字符且没按 Ctrl/Alt/Meta：**不**当键码发，交回输入法/锚点，
         *    由输入法组完整词、commitText 一次性刷进去。
         *
         * 第 2 条是"能打中文"的关键。之前把字母直接当 evdev 送 guest，等于绕开
         * 输入法，永远只能出英文（用户实测：只能打英文）。
         *
         * 前提是输入法锚点持焦点（软键盘在、输入法在管这批键）。锚点没焦点
         * （画布拿着焦点、没开输入法）就退回键码直通，保证英文和快捷键还能用。
         * Shift 不算修饰键：大写字母和符号由输入法给最终字符。
         */
        // 先把「已经不在组字」的过期 composing 清掉，避免上一轮输入法把这一轮
        // 所有硬件键永久挡在门外。
        WdIme.reconcileComposing("send")
        val imeVisible = WdIme.imeVisible()
        if (WdIme.composing && !imeVisible) {
            // 软键盘没显示：硬件键盘永远是 Linux 的。残留 composing 不能卡死终端。
            WdIme.cancelComposing("ime-hidden")
        }
        val hasCmdModifier = WdKeyPolicy.hasGuestCommandModifier(e.metaState)
        if (WdIme.composing) {
            if (!WdKeyPolicy.bypassesComposing(keyCode, e.metaState)) {
                Log.i(TAG, "key $keyCode left to IME: composing")
                return false
            }
            // Ctrl+CapsLock / Ctrl+Shift / Ctrl+C 等组合键不能被组字状态吃掉；
            // 先取消未提交的拼音组字，再把按键直通 guest。
            WdIme.cancelComposing("guest-shortcut-$keyCode")
        }
        if (!hasCmdModifier && e.isPrintingKey && imeVisible) {
            Log.i(TAG, "key $keyCode handed to IME (text path)")
            return false
        }

        // 硬件键的 metaState 不带 Ctrl/Alt/Meta 时，清掉上一轮可能丢失 keyup 的
        // 修饰键（Ctrl+CapsLock 被系统吃掉 keyup 后，guest 会以为 Ctrl 一直按着）。
        // 修饰键本身不跑这一条，避免正常抬键被重复发一次 keyup。
        if (e.deviceId >= 0 && !WdKeyPolicy.isModifierKey(keyCode)) {
            releaseStuckModifiers(runtime, e.metaState)
        }

        // Ignoring Android's autorepeat.
        if (e.repeatCount > 0 && mPressedKeys.contains(keyCode)) return true

        if (pressed) mPressedKeys.add(keyCode) else mPressedKeys.remove(keyCode)

        // 上游最后一行：mInjector.sendKeyEvent(scancode, keyCode, pressed)
        val scancode = evdevKeyCode(e)
        if (scancode <= 0) return true
        Log.i(TAG, "key evdev=$scancode android=$keyCode down=$pressed scan=${e.scanCode}")
        runtime.keyEvdev(
            if (pressed) WdBridge.Input.ACTION_DOWN else WdBridge.Input.ACTION_UP,
            scancode,
        )
        return true
    }

}
