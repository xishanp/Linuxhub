package com.doro.terminal.shell.wd

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.FrameLayout

/**
 * 手机系统输入法（软键盘）→ anland `INPUT_TYPE_TEXT_INPUT`。
 *
 * 照 anland-termux `SystemIME.java` 的核心：1x1 透明 EditText 当输入法锚点，
 * `ForwardingInputConnection` 把提交的文字与编辑键实时送进 guest。
 *
 * 与上游唯一的差别是「谁负责弹出键盘」：上游由额外按键栏的 ⌨ 显式 toggle，
 * 这里的弹出由使用方负责（左滑），所以锚点常驻持有焦点 —— 输入法弹出后
 * 把文字交给当前焦点 editor，就是这里。画布是 Surface，抢走焦点就全丢。
 */
internal class WdIme(
    private val runtime: WdRuntime,
    private val host: View,
) {
    companion object {
        /**
         * 当前会话的输入法接收点。左滑/返回键唤起系统输入法时必须把 IME 指到这里，
         * 指给画布（Surface）文字会全部丢失——那不是可编辑 View。
         */
        @Volatile
        var target: View? = null

        /**
         * 输入法正在组字（拼音/候选）。此期间**任何键都不许送进 guest**，
         * 否则拼音字母会混进终端再被退格删掉——就是之前"直接用本地的"那种观感。
         */
        @Volatile
        var composing: Boolean = false

        /**
         * 输入法锚点此刻是否持有焦点。
         *
         * 这是判断"字母该交给输入法组字，还是当键码直通 guest"的**唯一可靠依据**：
         * 锚点有焦点 ⇒ 输入法在管这批键（能打中文）；画布有焦点 ⇒ 没有输入法接管，
         * 只能按 evdev 直通（至少英文/快捷键可用）。
         */
        @Volatile
        var anchorFocused: Boolean = false

        /** 宿主画布。用来问系统「软键盘这会儿是不是真的在显示」。 */
        @Volatile
        private var hostView: View? = null

        /**
         * 软键盘是否真的显示着。
         *
         * 这才是"字母该交给输入法，还是当键码直通"的判据。不能用 anchorFocused：
         * 锚点会一直持有焦点（它是输入法的落点），那样即使软键盘收起，字母也会被
         * 交给输入法、然后无声消失。反过来，只有输入法真的举起来时它才会组字。
         */
        fun imeVisible(): Boolean {
            val v = hostView ?: return false
            return runCatching {
                v.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
            }.getOrDefault(false)
        }

        /** 只剩退格还用它：其余键全部走 WdKeyInput（有完整 keyCode→evdev 表）。 */
        private const val EVDEV_BACKSPACE = 14
    }

    private val context: Context = host.context

    private val hiddenInput: EditText = object : EditText(context) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            super.onCreateInputConnection(outAttrs)
            return Forwarding(this)
        }
    }.apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_ENTER_ACTION
        isSingleLine = true
        setBackgroundColor(Color.TRANSPARENT)
        isCursorVisible = false
        alpha = 0f
        isClickable = false
        isLongClickable = false
        layoutParams = FrameLayout.LayoutParams(1, 1)
    }

    init {
        (host.parent as? ViewGroup)?.addView(hiddenInput)
        target = hiddenInput
        hiddenInput.setOnFocusChangeListener { _, hasFocus -> anchorFocused = hasFocus }
        hostView = host
    }

    /** 输入法把文字交给当前焦点 editor；这里只提供接收点，不主动抢焦点。 */
    fun inputTarget(): View = hiddenInput

    private fun tapKey(evdev: Int) {
        if (evdev == 0) return
        WdBridge.key(0, evdev)
        WdBridge.key(1, evdev)
    }

    /**
     * 输入法 → guest。
     *
     * 组字（拼音/候选）**一律不送进 guest**：以前是边打边把字母送过去、缩回再
     * 发退格回删，所以 guest 里能看见拼音字母一闪一闪地进进出出（用户原话：
     * "直接用本地的"）。正确语义是用宿主/手机自己的输入法组字，**确认之后**把
     * 整段结果一次性刷进去。
     *
     * 但"绝不丢字"优先：有些输入法只走 setComposingText + finishComposingText，
     * 不调 commitText，所以 finish 时把残留补发。
     */
    private inner class Forwarding(target: View) : BaseInputConnection(target, false) {
        private val composing = StringBuilder()

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val s = text?.toString().orEmpty()
            composing.setLength(0)
            WdIme.composing = false
            send(s)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            // 只缓存在本地，不往 guest 塞任何字节。
            composing.setLength(0)
            composing.append(text?.toString().orEmpty())
            WdIme.composing = composing.isNotEmpty()
            return true
        }

        override fun finishComposingText(): Boolean {
            if (composing.isNotEmpty()) {
                send(composing.toString())
                composing.setLength(0)
            }
            WdIme.composing = false
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength.coerceAtLeast(0)) { tapKey(EVDEV_BACKSPACE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            // 可打印字符**不能**从这儿走：输入法该用 commitText 给最终文本（中文
            // 才有救），这里只放行控制键（退格/回车/Tab/方向/Esc/Delete…）。
            if (event.isPrintingKey) return false
            return WdKeyInput.send(runtime, event)
        }

        /**
         * 真·文本落点。
         *
         * 锁着 Shift/Ctrl/Alt 时（键盘条上点亮的那个），必须走**键码通道**才能带上
         * 修饰键：锁 Ctrl 打 "c" → Ctrl↓ C↓ C↑ Ctrl↑，终端里就是 ^C。
         * 没有锁就照旧走文本通道（中文、emoji、组合字符全靠它，anland 的 KEY
         * 事件没有 unicode 字段，非 ASCII 没法走键码）。
         */
        private fun send(text: String) {
            if (text.isEmpty()) return
            if (WdModLocks.any) {
                val strokes = WdModLocks.strokes(text)
                if (strokes != null) {
                    strokes.forEach { WdBridge.key(if (it.pressed) 0 else 1, it.keyCode) }
                    return
                }
            }
            WdBridge.textInput(text.toByteArray(Charsets.UTF_8))
        }
    }
}
