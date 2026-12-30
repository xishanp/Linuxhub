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

    /**
     * 无障碍过滤层要不要**抢**这一个键。
     *
     * 无障碍的按键过滤在 InputDispatcher 里，**先于窗口、也先于输入法**。所以它是
     * 唯一能把 Ctrl+C 从安卓输入法手里拿回来的位置：软键盘一举起来，输入法就
     * 把 Ctrl+C 当自己的"复制"吃掉，应用层连日志都收不到（实测：只剩退格
     * evdev=14，一个 Ctrl 都没有）。
     *
     * 但只能抢"输入法不该管"的键，否则中文就死了：
     *   * 组字中 —— 一个都不抢（拼音/候选/退格全归输入法）
     *   * 带 Ctrl / Alt / Meta —— 抢（组合键输入法管不着）
     *   * 控制键白名单 —— 抢（Esc/Tab/Enter/退格/Delete/方向/Home/End/PgUp/PgDn/F1-F12）
     *   * 其余可打印字符 —— 放行给输入法，由它组字后 commitText 整段刷入
     */
    fun shouldIntercept(event: KeyEvent): Boolean {
        // composing 是静态状态，可能停留在上一轮输入法/上一窗口；先回收过期标记，
        // 且软键盘没显示时绝不能因为 composing=true 把硬件键全放给 Android。
        WdIme.reconcileComposing("router")
        val imeVisible = WdIme.imeVisible()
        if (WdIme.composing && !imeVisible) WdIme.cancelComposing("ime-hidden")
        // 组合键与 CapsLock 必须在 composing 判断之前直通 guest。Ctrl+CapsLock /
        // Ctrl+Shift 被输入法吃掉后会留下卡死的组字状态，之后的硬件键全部失效。
        if (WdKeyPolicy.bypassesComposing(event.keyCode, event.metaState)) return true
        if (WdIme.composing) return false
        val meta = event.metaState and (
            KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_ON
            )
        if (meta != 0) return true
        return when (event.keyCode) {
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_CAPS_LOCK,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_INSERT,
            KeyEvent.KEYCODE_SYSRQ,
            KeyEvent.KEYCODE_F1,
            KeyEvent.KEYCODE_F2,
            KeyEvent.KEYCODE_F3,
            KeyEvent.KEYCODE_F4,
            KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_F6,
            KeyEvent.KEYCODE_F7,
            KeyEvent.KEYCODE_F8,
            KeyEvent.KEYCODE_F9,
            KeyEvent.KEYCODE_F10,
            KeyEvent.KEYCODE_F11,
            KeyEvent.KEYCODE_F12,
            -> true
            else -> false
        }
    }

    fun handleAccessibilityKey(event: KeyEvent): Boolean {
        val s = sink ?: return false
        val ok = s(event)
        Log.i(TAG, "a11yKey code=${event.keyCode} action=${event.action} sent=$ok")
        return ok
    }
}
