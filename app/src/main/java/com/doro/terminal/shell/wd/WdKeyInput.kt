package com.doro.terminal.shell.wd

import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent

/**
 * 键盘：**硬键盘路线** —— 照 SuperTurtleDev/anland v5 `MainActivity.forwardKeyToLinux`
 * 与 `KeyResolver` / `KeyPresses`，叠加 Termux:X11 的「输入法优先、不收回落」：
 *
 *   - 实体键（USB / 蓝牙 / 机身键）与键条合成键都从 [send] 进来；
 *   - 输入法会话活着时，普通打字键在 `WdKeyRouter.shouldIntercept` 那一层先**让路**
 *     给 Android 系统输入法（Gboard / 搜狗 / 讯飞…），输入法上屏的文字走 `WdIme`
 *     → `WdBridge.textInput`；输入法不收的键才落回这里；
 *   - Ctrl / Alt / Meta 命令组合、Ctrl/Alt/Meta 键本身、CapsLock 永远不让路，直接 evdev
 *     （Termux:X11 `no_modifiers` 的同一语义：Ctrl+C 不能变成字符 'c'）；
 *   - Android KeyEvent → evdev（scanCode 优先，保留键用映射表），
 *     按下/抬起按 `deviceId + scanCode` 账本配对，长按重复吞掉（guest 自己 repeat）；
 *   - 失焦/隐藏时用 [releaseAllForwardedKeys] 把还按着的键全部抬起；
 *   - 严格跟上游 `forwardKeyToLinux`：不吞 FLAG_CANCELED（吞了 UP 会让 guest 卡键）、
 *     按键路径不调用 [releaseStuckModifiers]（部分蓝牙键盘事件 metaState 不可靠，
 *     误抬 Shift/Ctrl 反而打乱 guest 的按下账本）、没有配对 DOWN 的 UP 不发；
 *   - 照 Termux:X11 补两条：`shouldBlockKeyEvent` 过滤键盘+触控板合体设备的杂散键；
 *     让路给输入法的键 UP 被吃掉时 50ms 补抬（[onKeyYieldedToIme]，对应 `imeBuggyKeys`）。
 *
 * 软键盘（含语音/手写）是另一条独立的路（`WdIme` → TEXT_INPUT / evdev），
 * 两条道共用同一条文本出口。唯一交汇：硬键回落进来时 [send] 调
 * `WdIme.onHardwareKey()` 把组字跟踪作废，避免下一次 commit 的退格删错位置。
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

    /** 最近一次 send 的运行时：给延迟补抬 [onKeyYieldedToIme] 用。 */
    @Volatile
    private var runtimeRef: WdRuntime? = null

    /**
     * 让路给输入法的键：UP 被输入法吃掉时的补抬账本（Termux:X11 `imeBuggyKeys` 同款）。
     * KeyIdentity → 挂着的 Runnable，50ms 到点还在账本里就补抬。
     */
    private val stuckGuards = java.util.concurrent.ConcurrentHashMap<Long, Runnable>()
    private val stuckGuardHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private const val STUCK_KEY_RELEASE_MS = 50L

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
     * 旧 Termux:X11 `InputEventSender.releaseStuckModifiers`：清掉触摸路径里
     * 残留的修饰键。**硬键盘路径不再调用它**（上游 Anland v5 的
     * `forwardKeyToLinux` 没有这一步；按键事件 metaState 不可靠时会误发 UP）。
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

    private fun cancelStuckGuard(id: Long) {
        stuckGuards.remove(id)?.let { stuckGuardHandler.removeCallbacks(it) }
    }

    /**
     * 由 `WdKeyRouter.onKeyYieldedToIme`（无障碍放行）调用：这条 UP 已经让路给
     * Android 输入法。
     *
     * 照 Termux:X11 `LorieView.dispatchKeyEventPreIme` 的 `imeBuggyKeys` 补发：
     * 输入法有时只吃 DOWN 不吃 UP（或反之），guest 那头这个键就永远按着
     * （Shift/Ctrl 卡住、后面只能输大写就是这一类）。UP 之后 50ms 如果这条键的
     * UP 还没从窗口回调回到 [send]（输入法吃掉了），就替它把 guest 那头抬起。
     * 正常回落时 [send] 会先 [cancelStuckGuard] 撤掉它，不会重复抬。
     */
    fun onKeyYieldedToIme(e: android.view.KeyEvent) {
        if (e.action != AndroidKeyEvent.ACTION_UP) return
        val rt = runtimeRef ?: return
        val id = keyIdentity(e)
        cancelStuckGuard(id)
        val task = Runnable {
            stuckGuards.remove(id)
            val evdev = forwardedKeys.remove(id) ?: return@Runnable
            if (forwardedKeys.containsValue(evdev)) return@Runnable
            mPressedKeys.remove(e.keyCode)
            Log.i(TAG, "ime-yield guard release evdev=$evdev android=${e.keyCode}")
            rt.keyEvdev(WdBridge.Input.ACTION_UP, evdev)
        }
        stuckGuards[id] = task
        stuckGuardHandler.postDelayed(task, STUCK_KEY_RELEASE_MS)
    }

    /**
     * 照 Termux:X11 `InputEventSender.shouldBlockKeyEvent`：
     * 键盘+触摸板一体的设备（部分蓝牙键盘的触控板）偶尔在触摸流里带出杂散按键，
     * 过滤掉别当真实键盘事件。字母键盘不拦；BACK/HOME/APP_SWITCH 不拦；带 STYLUS
     * 源的不拦。`InputDevice.getKeyboardType()` 是 API 29，旧系统不拦。
     */
    private fun shouldBlockKeyEvent(e: android.view.KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val device = e.device ?: return false
        if (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
        val sources = device.sources
        return (sources and InputDevice.SOURCE_KEYBOARD) != 0 &&
            (sources and (InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_TOUCHPAD)) != 0 &&
            (sources and InputDevice.SOURCE_STYLUS) == 0 &&
            e.keyCode != AndroidKeyEvent.KEYCODE_BACK &&
            e.keyCode != AndroidKeyEvent.KEYCODE_HOME &&
            e.keyCode != AndroidKeyEvent.KEYCODE_APP_SWITCH
    }

    /**
     * 硬键盘的 evdev 回落入口（无障碍 KeyInterceptor / Activity 窗口回调 /
     * OnKeyListener / 键条共用）。照 Anland v5 `MainActivity.forwardKeyToLinux`：
     *   - 只处理「输入法没接走」的键（让路规则在 `WdKeyRouter.shouldIntercept`）；
     *   - scancode 优先，down/up 按 KeyIdentity 账本配对；
     *   - 长按重复事件吞掉（键已经按住，guest 自己会 repeat；只吞账本里按着的）；
     *   - 不吞 FLAG_CANCELED、不调 releaseStuckModifiers（实测会回归）。
     */
    fun send(runtime: WdRuntime, e: android.view.KeyEvent): Boolean {
        val keyCode = e.keyCode
        val pressed = e.action == AndroidKeyEvent.ACTION_DOWN

        // anland 协议没有文本通道（keycode 之外无 unicode），ACTION_MULTIPLE 无意义。
        if (e.action == AndroidKeyEvent.ACTION_MULTIPLE) return true
        if (e.action != AndroidKeyEvent.ACTION_DOWN && e.action != AndroidKeyEvent.ACTION_UP) return false

        runtimeRef = runtime

        // 照 Termux:X11 InputEventSender.shouldBlockKeyEvent：合体触控板的杂散键。
        if (shouldBlockKeyEvent(e)) {
            Log.i(TAG, "blocked stray key code=$keyCode dev=${e.deviceId} src=${e.source}")
            return true
        }

        // 硬键直接改 guest 的光标/文本：先作废软键盘那条道的组字跟踪，两条道不交错。
        WdIme.onHardwareKey()

        val id = keyIdentity(e)

        // 照 Termux:X11 InputEventSender.sendKeyEvent：
        //   if (e.getRepeatCount() > 0 && mPressedKeys.contains(keyCode)) return true;
        // 账本里按着的键：自动重复直接吞（guest 自己 repeat）。账本里没有的重复
        // 事件（输入法吃了 DOWN、只有重复回落过来）照常往下发。
        if (e.repeatCount > 0 && forwardedKeys.containsKey(id)) return true

        // 不检查 FLAG_CANCELED：上游 forwardKeyToLinux 不检查。系统在窗口失焦时
        // 发的 ACTION_UP 会带这个标志，吞掉它 guest 就永远收不到那个键的抬起，
        // XKB 会把 Shift/Ctrl 当成一直按着（表现为后面只能输大写）。
        if (pressed) {
            // 新的一轮按下：撤掉上一轮 UP 挂着的补抬（Termux:X11 dispatchKeyEvent 同款）。
            cancelStuckGuard(id)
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

        // UP 正常回来了：撤掉让路时挂的补抬（Termux:X11 dispatchKeyEvent 同款）。
        cancelStuckGuard(id)
        // 上游配对规则：只有本窗口发过 DOWN 的键才发 UP；没有配对的不发，
        // 否则多出来的 release 会撞上 guest XKB 对重复抬键的处理。
        val downEvdev = forwardedKeys.remove(id)
        mPressedKeys.remove(keyCode)
        if (downEvdev == null) return true
        // 同一 evdev 还被别的键盘按着：先不抬（上游同款）。
        if (forwardedKeys.containsValue(downEvdev)) return true
        Log.i(TAG, "key evdev=$downEvdev android=$keyCode down=false scan=${e.scanCode} dev=${e.deviceId}")
        runtime.keyEvdev(WdBridge.Input.ACTION_UP, downEvdev)
        return true
    }
}
