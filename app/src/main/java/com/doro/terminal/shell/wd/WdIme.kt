package com.doro.terminal.shell.wd

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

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
private const val TAG_IME = "LinuxHubIME"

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

        /** 组合键按下/抬起要分时发送，不能占住输入法线程。 */
        private val emitExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "wd-key-emit")
            }

        /** 宿主画布。用来问系统「软键盘这会儿是不是真的在显示」。 */
        @Volatile
        private var hostView: View? = null

        /** 每个画布对应自己的 1x1 输入法锚点，避免多任务之间共用脱离窗口的旧锚点。 */
        private val instances =
            java.util.WeakHashMap<View, java.lang.ref.WeakReference<WdIme>>()

        /**
         * 显式请求当前画布对应的系统输入法。
         *
         * 输入法锚点必须已经挂进窗口；画布刚创建时 parent 还是 null，不能只把
         * 一个未 attach 的 EditText 记到静态 target 上就调用 showSoftInput。
         */
        fun showForHost(host: View): Boolean {
            val ime = synchronized(instances) { instances[host]?.get() } ?: return false
            ime.requestSoftKeyboard()
            return true
        }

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
        private const val EVDEV_FORWARD_DEL = 111
        private const val EVDEV_ENTER = 28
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
        synchronized(instances) {
            instances[host] = java.lang.ref.WeakReference(this)
        }
        hiddenInput.isFocusable = true
        hiddenInput.isFocusableInTouchMode = true
        hiddenInput.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        hiddenInput.setOnFocusChangeListener { _, hasFocus -> anchorFocused = hasFocus }
        hostView = host
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                attachAnchor()
            }

            override fun onViewDetachedFromWindow(v: View) {
                detachAnchor()
            }
        })
        if (host.isAttachedToWindow) attachAnchor() else host.post { attachAnchor() }
    }

    /**
     * 把 1x1 锚点挂到真正的窗口根 View 上。
     *
     * Compose AndroidView 的 factory 执行时 LorieView 还没加入窗口，host.parent 是
     * null；之前直接 `(host.parent as? ViewGroup)?.addView(...)` 等于什么都没做，
     * 后续 showSoftInput 只能对一个未 attach 的 EditText 空调用。
     */
    private fun attachAnchor(): Boolean {
        if (hiddenInput.isAttachedToWindow) return true
        if (!host.isAttachedToWindow) return false
        val root = host.rootView as? ViewGroup ?: return false
        (hiddenInput.parent as? ViewGroup)?.removeView(hiddenInput)
        hiddenInput.layoutParams = FrameLayout.LayoutParams(1, 1)
        root.addView(hiddenInput)
        target = hiddenInput
        return hiddenInput.isAttachedToWindow
    }

    private fun detachAnchor() {
        (hiddenInput.parent as? ViewGroup)?.removeView(hiddenInput)
        anchorFocused = false
        if (target === hiddenInput) target = null
    }

    private fun requestSoftKeyboard() {
        val wasAttached = hiddenInput.isAttachedToWindow
        if (!attachAnchor()) {
            host.postDelayed({ requestSoftKeyboard() }, 32L)
            return
        }
        if (!wasAttached) {
            hiddenInput.post { requestSoftKeyboardNow() }
        } else {
            requestSoftKeyboardNow()
        }
    }

    private fun requestSoftKeyboardNow() {
        if (!hiddenInput.isAttachedToWindow) {
            attachAnchor()
            if (!hiddenInput.isAttachedToWindow) return
        }
        hiddenInput.visibility = View.VISIBLE
        if (!hiddenInput.hasFocus()) {
            if (!hiddenInput.requestFocus()) hiddenInput.requestFocusFromTouch()
        }
        val imm = context.getSystemService(InputMethodManager::class.java)
        val accepted = imm?.showSoftInput(hiddenInput, InputMethodManager.SHOW_IMPLICIT) == true
        Log.i(
            TAG_IME,
            "showSoftInput attached=${hiddenInput.isAttachedToWindow} " +
                "focused=${hiddenInput.hasFocus()} accepted=$accepted",
        )
        if (accepted) return
        // 少数 ROM 在焦点刚切换的那一帧返回 false，等窗口完成一次 focus 再试；
        // 仍不接受时走 WindowInsetsController，避免只依赖 IMM 的 OEM 分支差异。
        hiddenInput.postDelayed({
            if (!hiddenInput.isAttachedToWindow) return@postDelayed
            if (!hiddenInput.hasFocus()) hiddenInput.requestFocus()
            val retried = imm?.showSoftInput(hiddenInput, InputMethodManager.SHOW_IMPLICIT) == true
            if (!retried) showImeViaInsets()
        }, 60L)
    }

    private fun showImeViaInsets() {
        var current: Context? = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        val activity = current as? Activity ?: return
        runCatching {
            WindowCompat.getInsetsController(activity.window, hiddenInput)
                .show(WindowInsetsCompat.Type.ime())
        }.onFailure { Log.w(TAG_IME, "show IME via insets failed", it) }
    }

    /**
     * 逐条发按键，**每条之间隔 10ms**。
     *
     * 实测：同一批（微秒级连发）送进去时，guest 把 Ctrl↓ 和 C↓ 当成同一批处理，
     * 修饰键状态来不及生效，结果只出来一个 `c`；而间隔 130ms 逐条发就能出 `^C`。
     * 真实键盘也是这个节奏，所以这里补上间隔。
     */
    private fun emitStrokes(strokes: List<DesktopKeys.Stroke>) {
        emitExecutor.execute {
            // 修饰键与主键之间留 180ms：真机上 130ms 间隔能出 ^C，40ms 连发不出。
            // 序列固定是 [修饰键↓…, 主键↓, 主键↑, 修饰键↑…]，所以主键↓ 的下标
            // = (size - 2) / 2。
            val keyDownIndex = ((strokes.size - 2) / 2).coerceAtLeast(0)
            strokes.forEachIndexed { index, stroke ->
                if (index > 0) {
                    android.os.SystemClock.sleep(if (index == keyDownIndex) 180 else 80)
                }
                // 走**和键条按键完全相同**的那条路（WdKeyInput.send），不直接碰
                // WdBridge：键条上 Ctrl+方向键/PgDn 是用户实测有效的，这里必须同源，
                // 否则又变成"两条实现、只有一条对"。
                WdKeyInput.sendRaw(runtime, stroke.keyCode, stroke.pressed)
            }
        }
    }

    /** 输入法把文字交给当前焦点 editor；这里只提供接收点，不主动抢焦点。 */
    fun inputTarget(): View = hiddenInput

    private fun tapKey(evdev: Int) {
        if (evdev == 0) return
        runtime.keyEvdev(WdBridge.Input.ACTION_DOWN, evdev)
        runtime.keyEvdev(WdBridge.Input.ACTION_UP, evdev)
    }

    /**
     * 输入法 → guest。**不认识是哪家输入法**，只按「字符」写分支。
     *
     * 任何软键盘（微信输入法 / Gboard / 搜狗 / 百度 / 讯飞 / 系统自带…）把字符交给
     * 应用只有三条路，这里全部接管：
     *
     *   1. `commitText()`       —— 最终上屏（Gboard、多数 IME 走这条）
     *   2. `setComposingText()` —— 组字过程中的每次增量（拼音/英文候选）
     *   3. `sendKeyEvent()`     —— 微信输入法、讯飞等把英文当按键直出
     *
     * 第四条 `replaceText()`（API 30）由 BaseInputConnection 内部转成 1/2，自动覆盖。
     *
     * 之前只接管 1，于是"Gboard 能用、微信输入法不能"——那是按输入法写分支，
     * 换台机器就废。现在锁着 Shift/Ctrl/Alt 时，字符 → evdev 键码 + 修饰键包一层；
     * 没锁时照旧走文本通道（中文上屏靠它）。
     */
    private inner class Forwarding(target: View) : BaseInputConnection(target, false) {
        /** 无锁组字中的文本，用于增量补差（语义同上游 replaceText）。 */
        private var composingText: String? = null

        /** 有锁时已经当组合键发出去的文本，避免"组字已发 + commit 再发一遍"。 */
        private var lockSent: String = ""

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val next = text?.toString().orEmpty()
            Log.i(TAG_IME, "commitText=\"${next.take(32)}\" len=${next.length} lock=${WdModLocks.any}")
            if (next.isEmpty()) {
                composingText = null
                lockSent = ""
                WdIme.composing = false
                return true
            }
            if (WdModLocks.any) {
                composingText = null
                WdIme.composing = false
                val tail = delta(next)
                deliver(tail, "commit")
                return true
            }
            replaceText(next, reuse = false)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val next = text?.toString().orEmpty()
            Log.i(TAG_IME, "setComposing=\"${next.take(32)}\" lock=${WdModLocks.any}")
            if (WdModLocks.any) {
                composingText = null
                WdIme.composing = false
                val tail = delta(next)
                deliver(tail, "composing")
                return true
            }
            replaceText(next, reuse = true)
            return true
        }

        override fun finishComposingText(): Boolean {
            composingText = null
            lockSent = ""
            WdIme.composing = false
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            repeat(beforeLength.coerceAtLeast(0)) { tapKey(EVDEV_BACKSPACE) }
            repeat(afterLength.coerceAtLeast(0)) { tapKey(EVDEV_FORWARD_DEL) }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
            deleteSurroundingText(beforeLength, afterLength)

        override fun performEditorAction(editorAction: Int): Boolean {
            // 软键盘上的"回车 / 搜索 / 完成"
            WdKeyInput.sendRaw(runtime, EVDEV_ENTER, true)
            WdKeyInput.sendRaw(runtime, EVDEV_ENTER, false)
            return true
        }

        /**
         * 输入法直接发按键事件。判定照 Termux:X11 `InputEventSender`：
         * 可打印字符当**字符**处理，控制键当**键码**处理。
         * 一律返回 true —— 否则输入法会再塞一遍文字，变成双份。
         */
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            Log.i(
                TAG_IME,
                "sendKeyEvent kc=${event.keyCode} down=${event.action == KeyEvent.ACTION_DOWN} " +
                    "uni=${event.unicodeChar} print=${event.isPrintingKey} " +
                    "meta=${event.metaState} lock=${WdModLocks.any}",
            )
            if ((event.flags and KeyEvent.FLAG_CANCELED) != 0) return true
            if (event.action == KeyEvent.ACTION_MULTIPLE) {
                event.characters?.let { deliver(it, "multiple") }
                return true
            }
            val ch = charOf(event)
            if (ch != null) {
                if (event.action == KeyEvent.ACTION_DOWN) deliver(ch, "keyevent")
                return true
            }
            WdKeyInput.sendRawEvent(runtime, event)
            return true
        }

        /** 键事件 → 可打印字符；控制键返回 null（走键码）。 */
        private fun charOf(e: KeyEvent): String? {
            val unicode = e.unicodeChar
            if (e.isPrintingKey) {
                if (unicode > 0) return String(Character.toChars(unicode))
                val kc = e.keyCode
                return when {
                    kc in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
                        ('a' + (kc - KeyEvent.KEYCODE_A)).toString()
                    kc in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                        ('0' + (kc - KeyEvent.KEYCODE_0)).toString()
                    kc == KeyEvent.KEYCODE_SPACE -> " "
                    else -> null
                }
            }
            if (e.keyCode == KeyEvent.KEYCODE_SPACE && unicode > 0) return " "
            return null
        }

        /** 有锁时算出"还没发过"的那一段：组字("c")→commit("c") 不能发两遍。 */
        private fun delta(next: String): String {
            val tail = when {
                next == lockSent -> ""
                next.startsWith(lockSent) -> next.substring(lockSent.length)
                else -> next
            }
            lockSent = next
            return tail
        }

        /** 统一出口：有锁 → 组合键（evdev）；无锁 → 文本通道（中文靠它）。 */
        private fun deliver(text: String, source: String) {
            if (text.isEmpty()) return
            if (WdModLocks.any) {
                val strokes = WdModLocks.strokes(text)
                Log.i(
                    TAG_IME,
                    "$source -> combo \"$text\" strokes=${strokes?.size ?: -1} " +
                        "s=${WdModLocks.shift} c=${WdModLocks.ctrl} a=${WdModLocks.alt}",
                )
                if (strokes != null) {
                    emitStrokes(strokes)
                    return
                }
                // 中文等非 ASCII：键码通道表达不了，退回文本上屏
            }
            Log.i(TAG_IME, "$source -> text \"${text.take(32)}\" lock=${WdModLocks.any}")
            sendText(text)
        }

        /** 无锁组字增量：变长补尾巴、变短退格、整体替换（照上游 replaceText）。 */
        private fun replaceText(newText: String, reuse: Boolean) {
            val old = composingText.orEmpty()
            if (old.isNotEmpty() && newText.isNotEmpty() &&
                (old.startsWith(newText) || newText.startsWith(old))
            ) {
                repeat((old.length - newText.length).coerceAtLeast(0)) { tapKey(EVDEV_BACKSPACE) }
                if (newText.length > old.length) sendText(newText.substring(old.length))
            } else {
                repeat(old.length) { tapKey(EVDEV_BACKSPACE) }
                if (newText.isNotEmpty()) sendText(newText)
            }
            composingText = if (reuse) newText else null
            WdIme.composing = reuse && newText.isNotEmpty()
        }

        private fun sendText(text: String) {
            if (text.isEmpty()) return
            WdBridge.textInput(text.toByteArray(Charsets.UTF_8), runtime.sessionId)
        }
    }
}
