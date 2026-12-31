package com.doro.terminal.shell.wd

import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent as AndroidKeyEvent

/**
 * 键盘：**硬键盘路线** —— 照 SuperTurtleDev/anland v5 `MainActivity.forwardKeyToLinux`
 * 与 `KeyResolver` / `KeyPresses`：
 *
 *   - 实体键（USB / 蓝牙 / 机身键）与键条合成键都从 [send] 进来，
 *     **不看输入法是否可见、不看 composing、绝不交给 Android IME**；
 *   - Android KeyEvent → evdev（scanCode 优先，保留键用映射表），
 *     按下/抬起按 `deviceId + scanCode` 账本配对，长按重复直接吞掉（guest 自己 repeat）；
 *   - 失焦/隐藏时用 [releaseAllForwardedKeys] 把还按着的键全部抬起；
 *   - [releaseStuckModifiers] 照 X11 `InputEventSender` 清残留修饰键。
 *
 * 软键盘（含语音/手写）是另一条完全独立的路（`WdIme` → TEXT_INPUT / evdev），
 * 两条道互不判断对方状态。唯一交汇：硬键进来时 [send] 调 `WdIme.onHardwareKey()`
 * 把软键盘那条道的组字跟踪作废，避免下一次软键盘 commit 的退格删错位置。
 *
 * anland 协议里 KEY 事件只有 keycode + state（没有 unicode 字段），字符由 guest 的
 * keymap 决定 —— 与上游 preferScancodes = true 等价。
 *
 * 独立成对象的原因：键盘不能挂在 SurfaceView 的生命周期上——桌面还在"等待首帧"时
 * SurfaceView 没建好，sink 就是空的，按键全部丢掉（现场实测）。
 */
internal object WdKeyInput {

    private const val TAG = "LinuxHubWD"

    private val mPressedKeys = java.util.TreeSet<Int>()

    /** 本窗口按下还没抬起的键：KeyIdentity → evdev（保持按下顺序）。 */
    private val forwardedKeys = java.util.LinkedHashMap<Long, Int>()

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

    /**
     * 照 Anland v5 `KeyResolver.resolveEvdevCode`：
     * 保留键（Meta/Search/Assist/F13-F24）的厂商 scanCode 不可信，先用映射表；
     * 其余 scanCode 优先，最后退回映射表。
     */
    private fun resolveEvdev(e: android.view.KeyEvent): Int {
        val kc = e.keyCode
        if (shouldPreferMappedKey(kc)) {
            val mapped = keyCodeToEvdev(kc)
            if (mapped > 0) return mapped
        }
        if (e.scanCode > 0) return e.scanCode
        return keyCodeToEvdev(kc)
    }

    /** 上游 `KeyResolver.shouldPreferMappedKey` 原样。 */
    private fun shouldPreferMappedKey(keyCode: Int): Boolean =
        keyCode == AndroidKeyEvent.KEYCODE_META_LEFT ||
            keyCode == AndroidKeyEvent.KEYCODE_META_RIGHT ||
            keyCode == AndroidKeyEvent.KEYCODE_SEARCH ||
            keyCode == AndroidKeyEvent.KEYCODE_ASSIST ||
            (keyCode in AndroidKeyEvent.KEYCODE_F13..AndroidKeyEvent.KEYCODE_F24)

    internal fun keyCodeToEvdev(kc: Int): Int = when (kc) {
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
        AndroidKeyEvent.KEYCODE_SEARCH -> 125
        AndroidKeyEvent.KEYCODE_ASSIST -> 125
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
     * 直发：**跳过所有判定**，把 evdev 码原样送进 guest。
     *
     * 专供两处：键条修饰键+软键盘字符的组合键（`WdModLocks.strokes` 产出的就是
     * evdev 码），以及软键盘组字增量里的退格/Delete。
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
     * 固定发 Linux `KEY_ENTER`（evdev 28）的完整 down/up，不经过组字跟踪或
     * `commitText("\n")` 那条文本通道：那些路径会把回车吞成组字结束或文字换行，
     * TUI 菜单和网页表单收不到键事件。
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
     * 既保证顺序不乱，也让软键盘/键条的回车与硬件等价。最多多等 12ms，无感。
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

    /** 由 `WdIme.sendKeyEvent` 调用：一条 KeyEvent 直接按 evdev 发出，不看任何状态。 */
    fun sendRawEvent(runtime: WdRuntime, e: android.view.KeyEvent): Boolean {
        val scancode = resolveEvdev(e)
        if (scancode <= 0) return false
        val pressed = e.action == AndroidKeyEvent.ACTION_DOWN
        Log.i(TAG, "raw-event evdev=$scancode android=${e.keyCode} down=$pressed")
        // 走串行队列：软键盘 ENTER / 方向键等的 down/up 常在同一毫秒到达（见上）。
        sendRawSequenced(runtime, scancode, pressed)
        return true
    }

    /** 同一个物理键的身份：deviceId + (scanCode 优先，否则取反的 keyCode)。上游 KeyPresses.identity。 */
    private fun keyIdentity(e: android.view.KeyEvent): Long {
        val key: Int = if (e.scanCode > 0) e.scanCode else -1 - e.keyCode
        return (e.deviceId.toLong() shl 32) or (key.toLong() and 0xffffffffL)
    }

    /** 窗口失焦 / 隐藏：把本窗口发过 DOWN 还没收到 UP 的键按逆序全部抬起。 */
    fun releaseAllForwardedKeys(runtime: WdRuntime) {
        if (forwardedKeys.isNotEmpty()) {
            val held = java.util.LinkedHashSet(forwardedKeys.values).toList()
            for (i in held.indices.reversed()) {
                Log.i(TAG, "release held evdev=${held[i]}")
                runtime.keyEvdev(WdBridge.Input.ACTION_UP, held[i])
            }
            forwardedKeys.clear()
        }
        mPressedKeys.clear()
    }

    /**
     * 硬键盘唯一的入口（无障碍 KeyInterceptor / Activity 窗口回调 / OnKeyListener /
     * 键条共用）。照 Anland v5 `MainActivity.forwardKeyToLinux`：
     *   - 不看输入法是否可见、不看 composing、绝不交给 IME；
     *   - scancode 优先，down/up 按 KeyIdentity 账本配对；
     *   - 长按重复事件直接吞掉（键已经按住，guest 自己会 repeat）。
     */
    fun send(runtime: WdRuntime, e: android.view.KeyEvent): Boolean {
        val keyCode = e.keyCode
        val pressed = e.action == AndroidKeyEvent.ACTION_DOWN

        if ((e.flags and AndroidKeyEvent.FLAG_CANCELED) == AndroidKeyEvent.FLAG_CANCELED) {
            // 用 Log.i 而不是 Log.d：ColorOS 会丢弃 debug 级日志，排查时看不见。
            Log.i(TAG, "FLAG_CANCELED key ignored: $e")
            return true
        }
        // anland 协议没有文本通道（keycode 之外无 unicode），ACTION_MULTIPLE 无意义。
        if (e.action == AndroidKeyEvent.ACTION_MULTIPLE) return true
        if (e.action != AndroidKeyEvent.ACTION_DOWN && e.action != AndroidKeyEvent.ACTION_UP) return false

        // 硬键直接改 guest 的光标/文本：先作废软键盘那条道的组字跟踪，两条道不交错。
        WdIme.onHardwareKey()

        // Android 的自动重复：DOWN 已经发给 guest 并按住了，guest 自己会连发。
        if (e.repeatCount > 0) return true

        // metaState 里没有的修饰键，清掉上一轮可能丢失 keyup 的残留
        // （Ctrl+CapsLock 被系统吃掉 keyup 后，guest 会以为 Ctrl 一直按着）。
        // 修饰键本身不跑这一条，避免正常抬键被重复发一次 keyup。
        if (e.deviceId >= 0 && !WdKeyPolicy.isModifierKey(keyCode)) {
            releaseStuckModifiers(runtime, e.metaState)
        }

        val id = keyIdentity(e)
        if (pressed) {
            val evdev = resolveEvdev(e)
            if (evdev <= 0) return false
            mPressedKeys.add(keyCode)
            val alreadyHeld = forwardedKeys.containsValue(evdev)
            forwardedKeys[id] = evdev
            if (!alreadyHeld) {
                Log.i(TAG, "key evdev=$evdev android=$keyCode down=true scan=${e.scanCode} dev=${e.deviceId}")
                runtime.keyEvdev(WdBridge.Input.ACTION_DOWN, evdev)
            }
            return true
        }

        val downEvdev = forwardedKeys.remove(id)
        val evdev = downEvdev ?: resolveEvdev(e)
        if (evdev <= 0) return false
        mPressedKeys.remove(keyCode)
        // 同一 evdev 还被别的键盘按着：先不抬（上游同款）。
        if (downEvdev != null && forwardedKeys.containsValue(downEvdev)) return true
        Log.i(TAG, "key evdev=$evdev android=$keyCode down=false scan=${e.scanCode} dev=${e.deviceId}")
        runtime.keyEvdev(WdBridge.Input.ACTION_UP, evdev)
        return true
    }
}
