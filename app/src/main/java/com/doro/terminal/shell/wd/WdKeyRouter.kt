package com.doro.terminal.shell.wd

import android.util.Log
import android.view.KeyEvent

/**
 * 键盘通道。
 *
 * 上游（无 root 的 anland-termux）用的不是 /dev/input（普通 app 读 /dev/input 是
 * Permission denied，本机实测），而是**无障碍服务 + FLAG_REQUEST_FILTER_KEY_EVENTS**：
 *   `KeyInterceptor extends AccessibilityService`（见同目录 KeyInterceptor.java，原样搬）
 * 系统在窗口分发之前把按键交给它，`onKeyEvent` → `handleAccessibilityKey` →
 * `KeyCodeMapper.getScanCode()` → evdev → anland KEY 事件。
 *
 * 这里的三个方法就是上游 `MainActivity` 的那三个入口，语义一致。
 */
internal object WdKeyRouter {

    private const val TAG = "LinuxHubWD"

    /** 桌面可见时才算"前台且有焦点"（上游用 instance.hasWindowFocus()）。 */
    @Volatile
    var desktopVisible: Boolean = false

    /** 窗口是否真的有焦点（由宿主 Activity 更新）。 */
    @Volatile
    var windowFocused: Boolean = false

    /** 真正投递按键的实现（指向 WdRuntime 的 KEY 通道）。 */
    @Volatile
    var sink: ((KeyEvent) -> Boolean)? = null

    fun hasWindowFocus(): Boolean = desktopVisible && windowFocused

    /** 无障碍拦截是否该生效：桌面在跑就拦，否则放行给系统。 */
    fun interceptEnabled(): Boolean = desktopVisible

    fun handleAccessibilityKey(event: KeyEvent): Boolean {
        val s = sink ?: return false
        val ok = s(event)
        Log.i(TAG, "a11yKey code=${event.keyCode} action=${event.action} sent=$ok")
        return ok
    }
}
