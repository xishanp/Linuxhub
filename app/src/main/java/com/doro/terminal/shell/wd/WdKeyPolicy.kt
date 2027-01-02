package com.doro.terminal.shell.wd

/**
 * 键盘判定纯函数（不引用 Android 类，JVM 单测直接覆盖）。
 *
 * 纯函数判定：修饰键识别、输入法回传按键（`WdIme.sendKeyEvent`）的组合键判定，
 * 以及 210 起外接硬键盘「先让路给 Android 外部输入法还是直接 evdev」的判定
 * （照 Termux:X11 `InputEventSender.no_modifiers` 语义：Ctrl/Alt/Meta 组合、
 * Ctrl/Alt/Meta 键本身与 CapsLock 永不让路）。
 */
internal object WdKeyPolicy {
    // Android KeyEvent metaState 位（避免 JVM 单测依赖 android.jar 桩实现）。
    const val META_ALT_ON = 0x00000002
    const val META_CTRL_ON = 0x00001000
    const val META_META_ON = 0x00010000

    // Android KeyEvent 键码。
    const val KEYCODE_ALT_LEFT = 57
    const val KEYCODE_ALT_RIGHT = 58
    const val KEYCODE_SHIFT_LEFT = 59
    const val KEYCODE_SHIFT_RIGHT = 60
    const val KEYCODE_CTRL_LEFT = 113
    const val KEYCODE_CTRL_RIGHT = 114
    const val KEYCODE_CAPS_LOCK = 115
    const val KEYCODE_META_LEFT = 117
    const val KEYCODE_META_RIGHT = 118

    // 编辑 / 导航键（不是文本，是给 guest 的编辑动作）。
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_TAB = 61
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67
    const val KEYCODE_PAGE_UP = 92
    const val KEYCODE_PAGE_DOWN = 93
    const val KEYCODE_ESCAPE = 111
    const val KEYCODE_FORWARD_DEL = 112
    const val KEYCODE_MOVE_HOME = 122
    const val KEYCODE_MOVE_END = 123
    const val KEYCODE_INSERT = 124
    const val KEYCODE_NUMPAD_ENTER = 160

    private const val META_GUEST_COMMAND =
        META_CTRL_ON or META_ALT_ON or META_META_ON

    fun hasGuestCommandModifier(metaState: Int): Boolean =
        (metaState and META_GUEST_COMMAND) != 0

    fun isModifierKey(keyCode: Int): Boolean = when (keyCode) {
        KEYCODE_SHIFT_LEFT, KEYCODE_SHIFT_RIGHT,
        KEYCODE_CTRL_LEFT, KEYCODE_CTRL_RIGHT,
        KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT,
        KEYCODE_META_LEFT, KEYCODE_META_RIGHT -> true
        else -> false
    }

    /** Ctrl/Alt/Meta 本身也必须走 guest 组合键链路，不能交给输入法。 */
    fun isGuestCommandModifierKey(keyCode: Int): Boolean = when (keyCode) {
        KEYCODE_CTRL_LEFT, KEYCODE_CTRL_RIGHT,
        KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT,
        KEYCODE_META_LEFT, KEYCODE_META_RIGHT -> true
        else -> false
    }

    /**
     * 输入法转交给我们的按键里，Ctrl/Alt/Meta 组合键、修饰键本身与 CapsLock
     * 必须按 evdev 直通 guest：不能把 Ctrl+C 当成普通字符 'c'。
     */
    fun bypassesComposing(keyCode: Int, metaState: Int): Boolean =
        hasGuestCommandModifier(metaState) ||
            isGuestCommandModifierKey(keyCode) ||
            keyCode == KEYCODE_CAPS_LOCK

    /**
     * 编辑 / 导航键：回车、退格、Delete、Tab、Esc、方向、Home/End、翻页、Insert。
     *
     * 这些键不是文本，而是给 guest 的编辑动作；没组字时必须直接走 evdev，不能让路给
     * Android 输入法（也不能落到锚点 EditText 上）：
     *   - 回车让路 → 输入法吞掉；就算输入法放行，单行锚点 EditText 的
     *     `shouldAdvanceFocusOnEnter()` 也把它当「换焦点」直接消费（什么都不做），
     *     guest 永远收不到换行 —— 这就是「蓝牙键盘回车失灵」；
     *   - Esc 让路 → 锚点 EditText 自己「清焦点 + 收输入法」并返回已处理；
     *   - 退格 / Delete / 方向 / Home / End 让路 → 输入法或锚点拿去改它自己的影子
     *     文本 / 光标，guest 收不到。
     *
     * 只有输入法正在组字（有 preedit）时才让路：回车确认候选、退格改 preedit 归输入法。
     */
    fun isEditingKey(keyCode: Int): Boolean = when (keyCode) {
        KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER,
        KEYCODE_DEL, KEYCODE_FORWARD_DEL,
        KEYCODE_TAB, KEYCODE_ESCAPE, KEYCODE_INSERT,
        KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT,
        KEYCODE_MOVE_HOME, KEYCODE_MOVE_END,
        KEYCODE_PAGE_UP, KEYCODE_PAGE_DOWN -> true
        else -> false
    }

    /**
     * 硬键盘这条键要不要「让路」给 Android 系统输入法先看（Termux:X11
     * `InputEventSender.sendKeyEvent` 里 `no_modifiers` 判定的同一语义）：
     *
     *   - Ctrl / Alt / Meta 组合（Ctrl+C、Alt+Tab 之类）不走输入法 → false，直接 evdev；
     *   - Ctrl / Alt / Meta 修饰键本身、CapsLock 也不交给输入法 → false；
     *   - 编辑 / 导航键（[isEditingKey]）只有输入法正在组字（[composing]）才让路 → false 直接 evdev；
     *   - 其余（字母、数字、Shift 组合、空格……）→ true：先给输入法，输入法不收再由
     *     窗口回调落回 `WdKeyInput.send` → evdev。
     */
    fun shouldYieldToIme(keyCode: Int, metaState: Int, composing: Boolean): Boolean {
        if (hasGuestCommandModifier(metaState)) return false
        if (isGuestCommandModifierKey(keyCode)) return false
        if (keyCode == KEYCODE_CAPS_LOCK) return false
        if (isEditingKey(keyCode) && !composing) return false
        return true
    }
}
