package com.doro.terminal.shell.wd

import android.util.Log
import android.view.InputDevice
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
 * 硬键盘的外部输入法（照 Termux:X11 的 `dispatchKeyEventPreIme` 返回 false +
 * `hardwareKbdScancodesWorkaround` 默认 true）：
 *   - 桌面窗口有焦点时，`WdIme` 的 1x1 锚点一直拿着焦点 → Android 输入法会话常驻
 *     （相当于 Termux:X11 的 LorieView；软键盘只是 show/hide，不影响会话）；
 *   - 输入法会话活着、且这条键不是 Ctrl/Alt/Meta 命令组合、也不是「没在组字时的
 *     编辑/导航键」时，[shouldIntercept] 返回 false（让路）：事件走 Android 正常分发
 *     → ViewPreImeInputStage → ImeInputStage，输入法（Gboard / 搜狗 / 讯飞…）接手
 *     组字、候选、上屏；
 *   - 输入法上屏的文字经 `WdIme` 的 InputConnection（commitText / setComposingText）
 *     → `WdBridge.textInput` 进 guest（软键盘中文用的同一条文本通道）；
 *   - 输入法不收的键（Esc / 方向 / 功能键 / 无输入法会话…）继续落到窗口回调
 *     `handleWdKey` → `WdKeyInput.send` → evdev，与上游 Anland 原样一致；
 *   - Ctrl / Alt / Meta 组合键、修饰键本身、CapsLock 永远不让路，直接 evdev
 *     （Termux:X11 同款 `no_modifiers` 语义：命令组合不能变成文本）。
 *
 * 只有少数系统键留给 Android 自己：BACK（桌面返回手势由 Activity 处理）、
 * HOME / APP_SWITCH（回桌面）、音量键（系统音量条）、媒体键（系统媒体会话）。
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

    /**
     * 上游 Anland `isMouseKeyEvent`：鼠标/相对鼠标合成的 KeyEvent。
     * 很多 ROM 会把鼠标右键或侧键合成成 KEYCODE_BACK；这条 KeyEvent 必须吞掉，
     * 否则会被我们的返回逻辑当成系统返回键（退出桌面 / 退出应用）。
     */
    internal fun isMouseKeySource(source: Int): Boolean =
        (source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
            (source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE

    fun isMouseKeyEvent(event: KeyEvent): Boolean = isMouseKeySource(event.source)

    /** 无障碍拦截是否该生效：桌面在跑就拦，否则放行给系统。 */
    fun interceptEnabled(): Boolean = desktopVisible

    /**
     * 无障碍过滤层要不要抢这一个键。
     *
     * 系统键留给 Android：BACK / HOME / APP_SWITCH / 音量 / 媒体键。
     * 其余键：输入法会话活着且 [WdKeyPolicy.shouldYieldToIme] 成立 → 让路给输入法；
     * 否则拦下来直接 evdev（上游 Anland 的「窗口有焦点就全拦」）。
     */
    fun shouldIntercept(event: KeyEvent): Boolean {
        if (!interceptEnabled()) return false
        when (event.keyCode) {
            // 系统自己处理的键：与上游 Termux:X11 TouchInputHandler.sendKeyEvent 的
            // 音量/媒体键分支、Anland 的返回键处理对齐。
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return false
        }
        if (shouldYieldToIme(event)) return false
        return true
    }

    /**
     * 这一条键是否让路给 Android 输入法：会话活着 + 不是 Ctrl/Alt/Meta 命令组合 +
     * （不是编辑/导航键，或者输入法此刻正在组字）。
     *
     * 编辑/导航键（回车、退格、Delete、Tab、Esc、方向、Home/End、翻页、Insert）在
     * 没组字时**不让路**：输入法会吞掉回车，单行锚点 EditText 也会把回车/Esc 直接
     * 消费掉，guest 收不到（「蓝牙键盘回车失灵」）。只有输入法有 preedit 时才让路，
     * 让它确认候选 / 改 preedit。
     */
    private fun shouldYieldToIme(event: KeyEvent): Boolean {
        if (!WdIme.hardwareImeReady()) return false
        val composing = WdIme.isComposingNow()
        val yield = WdKeyPolicy.shouldYieldToIme(event.keyCode, event.metaState, composing)
        if (WdKeyPolicy.isEditingKey(event.keyCode) && event.action == KeyEvent.ACTION_DOWN) {
            Log.i(TAG, "editingKey code=${event.keyCode} composing=$composing yield=$yield")
        }
        return yield
    }

    fun handleAccessibilityKey(event: KeyEvent): Boolean {
        val s = sink ?: return false
        val ok = s(event)
        Log.i(TAG, "a11yKey code=${event.keyCode} action=${event.action} sent=$ok")
        return ok
    }

    /**
     * 无障碍放行（让路给输入法）的键。
     *
     * 照 Termux:X11 `LorieView.dispatchKeyEventPreIme` 的 `imeBuggyKeys` 补发：
     * 输入法有时只吃 DOWN 不吃 UP（或者吃了 UP），guest 那头这个键就永远按着。
     * 这里把放行的 UP 交给 WdKeyInput 挂一个延迟检查，到点账本里还按着就补抬。
     */
    fun onKeyYieldedToIme(event: KeyEvent) {
        WdKeyInput.onKeyYieldedToIme(event)
    }

    /** 窗口失焦 / 桌面隐藏：把还按着的键抬起来，别让 guest 以为键一直按着。 */
    fun releaseForwardedKeys() {
        releaseSink?.invoke()
    }
}
