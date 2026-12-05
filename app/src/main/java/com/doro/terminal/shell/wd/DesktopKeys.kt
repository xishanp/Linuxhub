package com.doro.terminal.shell.wd

/**
 * 桌面端的「功能键」：把一次按键展开成一串 (keycode, pressed)，
 * 修饰键（Shift/Ctrl/Alt）按锁状态包在外面。纯逻辑，不碰 Android 视图，可单测。
 *
 * keycode 用的是 Android KeyEvent 的常量值，这里只写成数字，避免在单测里依赖
 * android.jar（JVM 单测里 KeyEvent.KEYCODE_* 全是 0）。
 */
internal object DesktopKeys {

    const val KEY_ESCAPE = 111
    const val KEY_TAB = 61
    const val KEY_SHIFT_LEFT = 59
    const val KEY_CTRL_LEFT = 113
    const val KEY_ALT_LEFT = 57
    const val KEY_HOME = 122
    const val KEY_END = 123
    const val KEY_PAGE_UP = 92
    const val KEY_PAGE_DOWN = 93
    const val KEY_DPAD_UP = 19
    const val KEY_DPAD_DOWN = 20
    const val KEY_DPAD_LEFT = 21
    const val KEY_DPAD_RIGHT = 22
    const val KEY_FORWARD_DEL = 112

    data class Stroke(val keyCode: Int, val pressed: Boolean)

    /**
     * 一次按键 = 修饰键按下 → 主键按下/抬起 → 修饰键抬起（反序）。
     *
     * 修饰键顺序固定 Shift → Ctrl → Alt；释放按相反顺序，和真实键盘的
     * 「后按先放」一致，不会留下卡住的修饰键。
     */
    fun sequence(keyCode: Int, shift: Boolean, ctrl: Boolean, alt: Boolean): List<Stroke> {
        val mods = ArrayList<Int>(3)
        if (shift) mods += KEY_SHIFT_LEFT
        if (ctrl) mods += KEY_CTRL_LEFT
        if (alt) mods += KEY_ALT_LEFT

        val out = ArrayList<Stroke>(mods.size * 2 + 2)
        mods.forEach { out += Stroke(it, true) }
        out += Stroke(keyCode, true)
        out += Stroke(keyCode, false)
        mods.asReversed().forEach { out += Stroke(it, false) }
        return out
    }
}
