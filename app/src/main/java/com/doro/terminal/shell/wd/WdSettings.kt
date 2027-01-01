package com.doro.terminal.shell.wd

import android.content.SharedPreferences

/**
 * 设置键名与默认值：**1:1 抄自 X11（Termux:X11 Lorie）**。
 *
 * 权威来源（生成的 Prefs 类，键名/默认值逐条对应）：
 *   `termux_x11_source/lorie/build/generated/java/com/termux/x11/Prefs.java`
 *   以及 `LoriePreferences.java` 里的可见性/可用性规则。
 *
 * 这里不做"我自己的命名"：键名、默认值、取值集合全部与上游一致，
 * 这样设置页换后端时不需要改任何键，也不会出现「同一个开关两种含义」。
 */
object WdSettings {

    // ---- 显示输出 ----
    const val DISPLAY_RESOLUTION_MODE = "displayResolutionMode" // native / scaled / exact / custom
    const val DISPLAY_SCALE = "displayScale"                   // Int, 默认 100
    const val DISPLAY_RESOLUTION_EXACT = "displayResolutionExact" // 默认 "1280x800"
    const val DISPLAY_RESOLUTION_CUSTOM = "displayResolutionCustom" // 默认 "1280x800"
    const val DISPLAY_FILTERING_MODE = "displayFilteringMode"  // nearest / bilinear
    const val ADJUST_RESOLUTION = "adjustResolution"           // 默认 false
    const val DISPLAY_STRETCH = "displayStretch"               // 默认 false（居中留黑边）
    const val RESEED = "Reseed"                                // 默认 true
    const val PIP = "PIP"                                      // 默认 false
    const val FULLSCREEN = "fullscreen"                        // 上游默认 false
    const val FORCE_ORIENTATION = "forceOrientation"           // auto / landscape / portrait，默认 auto
    const val HIDE_CUTOUT = "hideCutout"                       // 上游默认 false
    const val KEEP_SCREEN_ON = "keepScreenOn"                  // 默认 true

    // ---- 指针输入 ----
    const val TOUCH_MODE = "touchMode"                         // 完整桌面：1 触摸板 / 2 模拟触摸 / 3 直接触摸，默认 1
    const val GUEST_TOUCH_MODE = "guestTouchMode"              // 独立应用：同一套取值，但和桌面各存各的
    const val SCALE_TOUCHPAD = "scaleTouchpad"                 // 默认 true
    const val NATURAL_SCROLL = "naturalScroll"                 // 双指滚动方向：默认 true = 自然滚动（内容跟手，原行为）；false = 传统滚轮（反向）
    const val STYLUS_IS_MOUSE = "stylusIsMouse"                // 默认 false
    const val POINTER_CAPTURE = "pointerCapture"               // 默认 false
    const val TRANSFORM_CAPTURED_POINTER = "transformCapturedPointer" // no/c/cc/ud/at，默认 no
    const val CAPTURED_POINTER_SPEED_FACTOR = "capturedPointerSpeedFactor" // 默认 100
    const val TAP_TO_MOVE = "tapToMove"                        // 默认 false
    const val IGNORE_GAMEPAD_EVENTS = "ignoreGamepadEvents"    // 默认 false

    // ---- 键盘输入 ----
    const val PREFER_SCANCODES = "preferScancodes"
    const val HARDWARE_KBD_SCANCODES_WORKAROUND = "hardwareKbdScancodesWorkaround"
    /** 外接硬键盘是否优先交给 Android 系统输入法（非上游键名，WD 自己加的开关）。 */
    const val HARDWARE_KBD_USE_IME = "hardwareKbdUseIme"
    const val DEX_META_KEY_CAPTURE = "dexMetaKeyCapture"
    const val PAUSE_KEY_INTERCEPTING_WITH_ESC = "pauseKeyInterceptingWithEsc"
    const val ENFORCE_CHAR_BASED_INPUT = "enforceCharBasedInput"

    // ---- 其他行为 ----
    const val CLIPBOARD_ENABLE = "clipboardEnable"             // 默认 true
    const val SWIPE_UP_ACTION = "swipeUpAction"                // 默认 "no action"
    const val SWIPE_DOWN_ACTION = "swipeDownAction"            // 默认 "no action"

    fun displayResolutionMode(prefs: SharedPreferences): String =
        prefs.getString(DISPLAY_RESOLUTION_MODE, "native") ?: "native"

    fun displayScale(prefs: SharedPreferences): Int =
        prefs.getInt(DISPLAY_SCALE, 100)

    fun displayResolutionExact(prefs: SharedPreferences): String =
        prefs.getString(DISPLAY_RESOLUTION_EXACT, "1280x800") ?: "1280x800"

    fun displayResolutionCustom(prefs: SharedPreferences): String =
        prefs.getString(DISPLAY_RESOLUTION_CUSTOM, "1280x800") ?: "1280x800"

    fun adjustResolution(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(ADJUST_RESOLUTION, false)

    fun displayStretch(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(DISPLAY_STRETCH, false)

    /**
     * 默认「触摸板」：手机是触摸板语义，不是把屏幕当画板。
     * 模拟触摸（"2"）是绝对定位，手指点哪指针就跳哪，落点永远跟着手指走，
     * 和笔记本触摸板的手感完全不同——真机上就是「点哪指哪 + 光标乱跳」。
     * 想用绝对定位的用户仍然可以在设置里切回 "2"。
     */
    fun touchMode(prefs: SharedPreferences): String =
        prefs.getString(TOUCH_MODE, "1") ?: "1"

    fun scaleTouchpad(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(SCALE_TOUCHPAD, true)

    /**
     * 双指滚动方向：true = 自然滚动（内容跟随手指，默认，等于改动前的行为）；
     * false = 传统滚轮方向（内容反向于手指）。
     */
    fun naturalScroll(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(NATURAL_SCROLL, true)

    fun pointerSpeedFactor(prefs: SharedPreferences): Int =
        prefs.getInt(CAPTURED_POINTER_SPEED_FACTOR, 100)

    /**
     * 外接硬键盘优先走 Android 系统输入法（Termux:X11 `hardwareKbdScancodesWorkaround`
     * 的同一开关，默认 true）：
     *   true  = 硬键先给输入法，输入法不收再落回 evdev（`WdKeyRouter.shouldIntercept` 让路）；
     *   false = 纯 evdev 直通 guest，等于 Anland 原样。
     * 没有输入法会话（没启用任何输入法）时也会自动回到纯 evdev。
     */
    fun hardwareKbdUseIme(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(HARDWARE_KBD_USE_IME, true)
}
