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

        private const val EVDEV_ESC = 1
        private const val EVDEV_BACKSPACE = 14
        private const val EVDEV_TAB = 15
        private const val EVDEV_ENTER = 28
        private const val EVDEV_UP = 103
        private const val EVDEV_LEFT = 105
        private const val EVDEV_RIGHT = 106
        private const val EVDEV_DOWN = 108
        private const val EVDEV_DELETE = 111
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
    }

    /** 输入法把文字交给当前焦点 editor；这里只提供接收点，不主动抢焦点。 */
    fun inputTarget(): View = hiddenInput

    private fun tapKey(evdev: Int) {
        if (evdev == 0) return
        WdBridge.key(0, evdev)
        WdBridge.key(1, evdev)
    }

    /** 组合中的文字只补发新增的尾巴，避免每个拼音字母都退格重画。 */
    private inner class Forwarding(target: View) : BaseInputConnection(target, false) {
        private val composing = StringBuilder()

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val s = text?.toString().orEmpty()
            if (composing.isNotEmpty() && composing.toString() == s) {
                composing.setLength(0)
                return true
            }
            composing.setLength(0)
            send(s)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            replaceComposing(text?.toString().orEmpty())
            return true
        }

        override fun finishComposingText(): Boolean {
            composing.setLength(0)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength.coerceAtLeast(0)) { tapKey(EVDEV_BACKSPACE) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            // 一次物理按键会进来两个 KeyEvent：ACTION_DOWN 和 ACTION_UP。两个都当
            // 一次完整 tap 发出去，就是「按一下退格删两个字」——上游 SystemIME.java
            // 是按 action 分的，这里照做。长按重复走的是带 repeatCount 的 DOWN，
            // 不受影响。
            if (event.action != KeyEvent.ACTION_DOWN) return true
            tapKey(evdevFor(event.keyCode))
            return true
        }

        private fun replaceComposing(next: String) {
            val cur = composing.toString()
            if (next == cur) return
            if (next.startsWith(cur)) {
                send(next.substring(cur.length))
            } else {
                var common = 0
                while (common < cur.length && common < next.length && cur[common] == next[common]) common++
                repeat(cur.length - common) { tapKey(EVDEV_BACKSPACE) }
                send(next.substring(common))
            }
            composing.setLength(0)
            composing.append(next)
        }

        private fun send(text: String) {
            if (text.isEmpty()) return
            WdBridge.textInput(text.toByteArray(Charsets.UTF_8))
        }

        private fun evdevFor(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> EVDEV_BACKSPACE
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> EVDEV_ENTER
            KeyEvent.KEYCODE_TAB -> EVDEV_TAB
            KeyEvent.KEYCODE_ESCAPE -> EVDEV_ESC
            KeyEvent.KEYCODE_DPAD_UP -> EVDEV_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> EVDEV_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> EVDEV_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> EVDEV_RIGHT
            KeyEvent.KEYCODE_FORWARD_DEL -> EVDEV_DELETE
            else -> 0
        }
    }
}
