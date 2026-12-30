package com.doro.terminal.shell.wd

/**
 * 硬件键盘 → guest / 输入法 的纯判定逻辑。
 *
 * 不引用 Android 类，JVM 单测可以直接覆盖组字、软键盘可见性和组合键边界。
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

    /** Ctrl/Alt/Meta 本身也必须走 guest 组合键链路，不能交给中文输入法。 */
    fun isGuestCommandModifierKey(keyCode: Int): Boolean = when (keyCode) {
        KEYCODE_CTRL_LEFT, KEYCODE_CTRL_RIGHT,
        KEYCODE_ALT_LEFT, KEYCODE_ALT_RIGHT,
        KEYCODE_META_LEFT, KEYCODE_META_RIGHT -> true
        else -> false
    }

    /**
     * 组字期间仍然必须直通 guest 的硬件键。
     *
     * Ctrl/Alt/Meta 组合、修饰键本身与 CapsLock 不可交给输入法：
     * 否则 Android/输入法会把它们吃掉并留下 composing 状态，后续硬件键
     * 全部被挡在门外，表现就是「终端突然打不了字、右下角却跳到拼音」。
     */
    fun bypassesComposing(keyCode: Int, metaState: Int): Boolean =
        hasGuestCommandModifier(metaState) ||
            isGuestCommandModifierKey(keyCode) ||
            keyCode == KEYCODE_CAPS_LOCK

    /**
     * 这一条硬件键是否该由 guest 接收。
     *
     * - 软键盘没显示：硬件键盘永远是 Linux 的，残留 composing 不能卡死终端；
     * - 软键盘显示且正在组字：只有组合键 / CapsLock 直通，其余留给输入法；
     * - 软键盘显示、未组字：可打印字符交给输入法（中文），控制键直通 guest。
     */
    fun shouldRouteToGuest(
        keyCode: Int,
        metaState: Int,
        isPrintingKey: Boolean,
        imeVisible: Boolean,
        composing: Boolean,
    ): Boolean {
        if (!imeVisible) return true
        if (bypassesComposing(keyCode, metaState)) return true
        if (composing) return false
        if (isPrintingKey && !hasGuestCommandModifier(metaState)) return false
        return true
    }
}
