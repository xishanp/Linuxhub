package com.doro.terminal.shell.wd

import android.util.Log
import android.view.KeyEvent

/**
 * 键盘通道（硬键盘路线）。
 *
 * 上游（anland / anland-termux）用的不是 /dev/input（普通 app 读 /dev/input 是
 * Permission denied，本机实测），而是**无障碍服务 + FLAG_REQUEST_FILTER_KEY_EVENTS**：
 *   `KeyInterceptor extends AccessibilityService`（见同目录 KeyInterceptor.java）
 * 系统在窗口分发之前把按键交给它，`onKeyEvent` → `handleAccessibilityKey` →
 * `WdKeyInput.send` → evdev → anland KEY 事件。
 *
 * 照 Anland v5 的 `KeyInterceptor`：**窗口有焦点就全拦**。硬键盘和 Android 输入法是
 * 两条互不相交的道——实体键永远直接进 guest，不看软键盘是否弹出、不看 composing、
 * 没有白名单（以前按 composing/meta 挑着拦，结果软键盘一举起来实体字母就被
 * Android 输入法吞掉，issue #23）。
 *
 * 只有少数系统键留给 Android 自己：BACK（桌面返回手势由 Activity 处理）、
 * HOME / APP_SWITCH（回桌面）、音量键（系统音量条）。
 */
internal object WdKeyRouter {

    private const val TAG = "LinuxHubWD"

    /** 桌面可见时才算"前台且有焦点"（上游用 instance.hasWindowFocus()）。 */
    @Volatile
    var desktopVisible: Boolean = false

    /** 窗口是否真的有焦点（由宿主 Activity 更新）。 */
    @Volatile
    var windowFocused: Boolean = false

    /** 真正投递按键的实现（指向 WdKeyInput.send 的硬键盘通道）。 */
    @Volatile
    var sink: ((KeyEvent) -> Boolean)? = null

    /** 窗口失焦/隐藏时把还按着的键抬起来（键条/软键盘/硬键共用）。 */
    @Volatile
    var releaseSink: (() -> Unit)? = null

    fun hasWindowFocus(): Boolean = desktopVisible && windowFocused

    /** 无障碍拦截是否该生效：桌面在跑就拦，否则放行给系统。 */
    fun interceptEnabled(): Boolean = desktopVisible

    /**
     * 无障碍过滤层要不要抢这一个键（上游 KeyInterceptor：有焦点就全拦）。
     * 系统键留给 Android：BACK / HOME / APP_SWITCH / 音量。
     */
    fun shouldIntercept(event: KeyEvent): Boolean {
        if (!interceptEnabled()) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE -> false
            else -> true
        }
    }

    fun handleAccessibilityKey(event: KeyEvent): Boolean {
        val s = sink ?: return false
        val ok = s(event)
        Log.i(TAG, "a11yKey code=${event.keyCode} action=${event.action} sent=$ok")
        return ok
    }

    /** 窗口失焦 / 桌面隐藏：把还按着的键抬起来，别让 guest 以为键一直按着。 */
    fun releaseForwardedKeys() {
        releaseSink?.invoke()
    }
}
