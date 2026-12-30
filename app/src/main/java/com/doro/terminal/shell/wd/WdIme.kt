package com.doro.terminal.shell.wd

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute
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

        /** 点空白处时收起系统输入法，不抢画布焦点。 */
        fun hideForHost(host: View): Boolean {
            val ime = synchronized(instances) { instances[host]?.get() } ?: return false
            ime.hideSoftKeyboard()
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
            // WindowInsets.Type / isVisible 是 API 30 才加的；Android 11 及以下没有
            // 这个查询接口，按未显示处理，硬件键走 evdev 直通、软键盘仍走文本通道。
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            // 独立应用和完整桌面可能同时持有各自的画布与锚点：只盯最后创建的那个
            // 会问错窗口（另一个窗口的 IME 明明在显示却报 false）。这里问所有还活着
            // 的画布，任一窗口显示系统输入法就算显示。
            val hosts = synchronized(instances) { instances.keys.toList() }
            return hosts.any { v ->
                runCatching {
                    v.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
                }.getOrDefault(false)
            }
        }

        /**
         * 丢弃所有画布锚点上尚未提交的组字内容并清掉静态 composing 标记。
         *
         * 触发点：软键盘收起 / 窗口失焦 / 桌面退出 / 硬件组合键直通 guest。
         * 不清的话，输入法或系统吃掉一次 finish 后，下一次会话会永久丢键。
         */
        fun cancelComposing(reason: String) {
            val live = synchronized(instances) {
                instances.values.mapNotNull { it.get() }
            }
            live.forEach { it.discardComposition(reason) }
            composing = false
            if (live.isEmpty()) Log.i(TAG_IME, "cancelComposing[$reason] no-instance")
        }

        /**
         * 如果 composing 标记还在，但所有锚点都已经没有 composing span，说明
         * 输入法/系统已经结束了组字，只是没回调 finish。把过期标记回收掉。
         */
        fun reconcileComposing(reason: String) {
            if (!composing) return
            val hasSpan = synchronized(instances) {
                instances.values.any { ref -> ref.get()?.isEditableComposing() == true }
            }
            if (!hasSpan) {
                composing = false
                Log.i(TAG_IME, "clear stale composing[$reason]")
            }
        }

        /** 只剩退格还用它：其余键全部走 WdKeyInput（有完整 keyCode→evdev 表）。 */
        private const val EVDEV_BACKSPACE = 14
        private const val EVDEV_FORWARD_DEL = 111
    }

    private val context: Context = host.context

    /**
     * 已同步进 guest 的锚点文本。
     *
     * 它不包含仍在组字（composing span）里的拼音/候选：组字期间只留在隐藏
     * EditText 中，等 commit/finish 之后才按差异一次性镜像给 guest。
     */
    private var mirroredText: String = ""

    /** 正在由 InputConnection 自己改 Editable，TextWatcher 不要重复处理。 */
    private var internalEditDepth: Int = 0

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
        // 硬件键盘在 IME 可见时会由 EditText 自己直接改 Editable，不经过
        // InputConnection 回调。以前这里少了监听，硬件字母会积压在隐藏输入框里，
        // 直到下一次软键盘 commit 才被一起冲出去（issue #23）。
        hiddenInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (internalEditDepth > 0) return
                if (isEditableComposing(s)) {
                    WdIme.composing = true
                    return
                }
                WdIme.composing = false
                syncMirrored("watcher")
            }
        })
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

    private fun isEditableComposing(editable: Editable? = hiddenInput.text): Boolean {
        if (editable == null) return false
        return BaseInputConnection.getComposingSpanStart(editable) >= 0
    }

    /**
     * 取消当前锚点的组字：删掉未提交的拼音区间，清掉 composing span，并把锚点
     * 恢复到「已经镜像给 guest」的文本（mirroredText），避免下一次 commit 把被取消
     * 的拼音当成已提交内容算进 diff。
     */
    private fun discardComposition(reason: String) {
        val editable = hiddenInput.text
        var removed = 0
        if (editable != null) {
            val start = BaseInputConnection.getComposingSpanStart(editable)
            val end = BaseInputConnection.getComposingSpanEnd(editable)
            internalEditDepth++
            try {
                if (start >= 0 && end > start) {
                    val safeStart = start.coerceIn(0, editable.length)
                    val safeEnd = end.coerceIn(safeStart, editable.length)
                    editable.delete(safeStart, safeEnd)
                    removed = safeEnd - safeStart
                }
                BaseInputConnection.removeComposingSpans(editable)
                if (editable.toString() != mirroredText) {
                    editable.replace(0, editable.length, mirroredText)
                    Selection.setSelection(editable, editable.length)
                }
            } finally {
                internalEditDepth--
            }
        }
        composing = false
        Log.i(TAG_IME, "discardComposing[$reason] removed=$removed")
    }

    /** 把锚点当前文本和「已经镜像给 guest 的文本」做一次差异同步。 */
    private fun syncMirrored(tag: String) {
        val now = hiddenInput.text?.toString().orEmpty()
        val old = mirroredText
        if (now == old) return

        var common = 0
        val n = minOf(old.length, now.length)
        while (common < n && old[common] == now[common]) common++
        val del = old.length - common
        val add = now.substring(common)
        Log.i(TAG_IME, "sync[$tag] del=$del add=\"${add.take(24)}\" len=${now.length}")

        // 退格也走文本通道：guest 的 text_keysym 会把 '\b' 映射成 BackSpace。
        // 这样「删几个 + 补什么」是同一条 anland TEXT_INPUT 队列里的一条消息，
        // 不再跟键盘事件通道（nativeKey → clutter 虚拟键盘）抢顺序。
        mirrorToGuest(del, add)
        mirroredText = now
    }

    private fun mirrorToGuest(del: Int, add: String) {
        if (del <= 0 && add.isEmpty()) return
        if (WdEnterText.hasEnter(add)) {
            // 兜底：任何没被上面 InputConnection 分支挡住的换行，也只能发回车键，
            // 绝不能把 '\n' 当文字送进 guest（网页表单和 TUI 不认文本换行）。
            var pendingBackspaces = del
            for (segment in WdEnterText.split(add)) {
                if (segment.enter) {
                    if (pendingBackspaces > 0) {
                        sendTextPayload("\b".repeat(pendingBackspaces))
                        pendingBackspaces = 0
                    }
                    Log.i(TAG_IME, "mirror newline -> enter evdev=28")
                    WdKeyInput.sendEnter(runtime)
                } else {
                    val text = segment.text.orEmpty()
                    val prefix = if (pendingBackspaces > 0) "\b".repeat(pendingBackspaces) else ""
                    pendingBackspaces = 0
                    sendTextPayload(prefix + text)
                }
            }
            if (pendingBackspaces > 0) sendTextPayload("\b".repeat(pendingBackspaces))
            return
        }
        val payload = buildString(del + add.length) {
            repeat(del) { append('\b') }
            append(add)
        }
        sendTextPayload(payload)
    }

    private fun sendTextPayload(payload: String) {
        if (payload.isEmpty()) return
        val rc = WdBridge.textInput(
            payload.toByteArray(Charsets.UTF_8),
            runtime.sessionId,
        )
        if (rc != 0) Log.w(TAG_IME, "textInput rc=$rc len=${payload.length}")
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
        discardComposition("detach")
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

    private fun hideSoftKeyboard() {
        discardComposition("soft-keyboard-hide")
        val imm = context.getSystemService(InputMethodManager::class.java)
        runCatching { imm?.hideSoftInputFromWindow(hiddenInput.windowToken, 0) }
        var current: Context? = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        val activity = current as? Activity ?: return
        runCatching {
            WindowCompat.getInsetsController(activity.window, hiddenInput)
                .hide(WindowInsetsCompat.Type.ime())
        }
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
        WdKeyInput.sendRawSequenced(runtime, evdev, true)
        WdKeyInput.sendRawSequenced(runtime, evdev, false)
    }

    /**
     * 输入法 → guest。
     *
     * 输入法眼里的「输入框」就是锚点 EditText 自己：真实文本、选区、组字区间都在它身上。
     * `BaseInputConnection(target, true)` + `getEditable()` 指到锚点自己的 Editable，
     * 于是 commitText / setComposingText / deleteSurroundingText / replaceText /
     * setComposingRegion 全部由系统基类按真实可编辑文本处理；
     * getTextBeforeCursor / getSurroundingText / getExtractedText 读到的也都是真值。
     *
     * 我们只剩一件事：组字期间只改锚点，不往 guest 发；等 commit / finish 后再把
     * 锚点文本和「上次镜像进 guest 的文本」比一次 diff，补上退格和最终文本。
     * 硬件键盘在 IME 可见时可能由 EditText 直接改 Editable，这部分由 TextWatcher
     * 接到同一个出口，避免字母积压在隐藏输入框里。
     *
     * 以前这里是 `BaseInputConnection(target, false)` 加手写 replaceText：锚点 buffer
     * 永远是空的、不回读，deleteSurroundingText 退格也不改自己的账本。语音/手写这类
     * 会「回读 + 改前面已经上屏的字」的输入法，一改字就把前面整段删掉，整改的字又
     * 上不到 guest，就是录屏里那个样子。
     */
    private inner class Forwarding(target: View) : BaseInputConnection(target, true) {

        /** 有锁时已经当组合键发出去的文本，避免"组字已发 + commit 再发一遍"。 */
        private var lockSent: String = ""

        /**
         * 释放一次性修饰键锁（输入法文本路径）。
         *
         * 锁表示"下一次输入包一层修饰键"，作用域是一次输入（一次 commit /
         * 一次组字结束 / 一次按键事件），不是一直按住。以前没人释放，点过键条
         * 的 Ctrl 之后所有输入都带着 Ctrl：Ctrl+Space 之后终端打不了字就是它。
         */
        private fun releaseLock() {
            lockSent = ""
            WdModLocks.clear()
        }

        /** 自己调用 super 改 Editable 时临时屏蔽 TextWatcher，避免重复同步。 */
        private inline fun <T> withInternalEdit(block: () -> T): T {
            internalEditDepth++
            try {
                return block()
            } finally {
                internalEditDepth--
            }
        }

        /** 组字结束（或本来就不在组字）时，按 Editable 的真实内容同步差异。 */
        private fun settle(tag: String) {
            val composing = isEditableComposing()
            WdIme.composing = composing
            if (!composing) {
                lockSent = ""
                syncMirrored(tag)
            }
        }

        /**
         * 回车前若还有输入法组字没结束，先把已显示在锚点里的内容按文字同步掉，
         * 再把组字状态清掉。否则回车要么被组字吃掉，要么跟在未提交的拼音后面。
         */
        private fun finishCompositionForEnter(source: String) {
            if (isEditableComposing()) {
                withInternalEdit { super.finishComposingText() }
            }
            WdIme.composing = false
            syncMirrored("enter-$source")
        }

        /** 软键盘回车的唯一出口：无视组字/文本 diff，固定发 Linux Enter。 */
        private fun sendEnter(source: String) {
            Log.i(TAG_IME, "$source -> enter evdev=28")
            WdKeyInput.sendEnter(runtime)
        }

        /** 输入法把回车塞进一段文字（如 "\\n" 或 "a\\nb"）时按顺序拆成文字 + 回车。 */
        private fun commitTextWithEnter(text: String, newCursorPosition: Int): Boolean {
            var ok = true
            for (segment in WdEnterText.split(text)) {
                if (segment.enter) {
                    finishCompositionForEnter("commit")
                    sendEnter("commit-newline")
                    continue
                }
                val chunk = segment.text.orEmpty()
                if (chunk.isEmpty()) continue
                if (WdModLocks.any) {
                    WdIme.composing = false
                    deliver(delta(chunk), "commit")
                    releaseLock()
                } else {
                    ok = withInternalEdit {
                        super.commitText(chunk, newCursorPosition)
                    } && ok
                    settle("commit-text")
                }
            }
            return ok
        }

        private fun replaceTextWithEnter(
            start: Int,
            end: Int,
            text: CharSequence,
            newCursorPosition: Int,
            textAttribute: TextAttribute?,
        ): Boolean {
            var ok = true
            var firstReplacement = true
            for (segment in WdEnterText.split(text.toString())) {
                if (segment.enter) {
                    finishCompositionForEnter("replace")
                    sendEnter("replace-newline")
                    firstReplacement = false
                    continue
                }
                val chunk = segment.text.orEmpty()
                if (chunk.isEmpty()) continue
                ok = if (firstReplacement) {
                    withInternalEdit {
                        super.replaceText(start, end, chunk, newCursorPosition, textAttribute)
                    } && ok
                } else {
                    withInternalEdit { super.commitText(chunk, newCursorPosition) } && ok
                }
                firstReplacement = false
                settle("replace")
            }
            return ok
        }

        /**
         * 输入法看到的 buffer 必须是锚点自己的 Editable。
         * 默认实现给的是 BaseInputConnection 内部那个空壳 mEditable——输入法问
         * 「光标前面有什么字」永远拿到空，语音/手写整理文字就全废。
         */
        override fun getEditable(): Editable = hiddenInput.text

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val next = text?.toString().orEmpty()
            Log.i(TAG_IME, "commitText=\"${next.take(32)}\" len=${next.length} lock=${WdModLocks.any}")
            if (WdEnterText.hasEnter(next)) {
                return commitTextWithEnter(next, newCursorPosition)
            }
            if (WdModLocks.any) {
                WdIme.composing = false
                deliver(delta(next), "commit")
                // 这一次输入（commit）就是这把锁的全部作用范围：发完即弹起。
                // 挂在锁上不弹，后面每个字都会被当成 Ctrl+字母。
                releaseLock()
                return true
            }
            val ok = withInternalEdit { super.commitText(text ?: "", newCursorPosition) }
            settle("commit")
            return ok
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            val next = text?.toString().orEmpty()
            Log.i(TAG_IME, "setComposing=\"${next.take(32)}\" lock=${WdModLocks.any}")
            if (WdEnterText.hasEnter(next)) {
                return commitTextWithEnter(next, newCursorPosition)
            }
            if (WdModLocks.any) {
                WdIme.composing = false
                deliver(delta(next), "composing")
                return true
            }
            val ok = withInternalEdit { super.setComposingText(text ?: "", newCursorPosition) }
            val composing = isEditableComposing() || next.isNotEmpty()
            WdIme.composing = composing
            if (!composing) {
                lockSent = ""
                syncMirrored("composing-clear")
            }
            return ok
        }

        override fun finishComposingText(): Boolean {
            if (WdModLocks.any) {
                // 锁着修饰键时组字内容已经在 setComposingText 里按组合键发过；
                // 组字结束就释放锁，否则下一个字还带着 Ctrl。
                WdIme.composing = false
                releaseLock()
                return true
            }
            val ok = withInternalEdit { super.finishComposingText() }
            // 有些输入法只走 setComposingText + finish，不单独 commitText；这里兜底
            // 把留在 Editable 里的最终文字同步进 guest。
            settle("finish")
            return ok
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            val ok = withInternalEdit { super.setComposingRegion(start, end) }
            settle("region")
            return ok
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val ok = withInternalEdit { super.deleteSurroundingText(beforeLength, afterLength) }
            settle("delete")
            return ok
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            val ok = withInternalEdit {
                super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }
            settle("deleteCp")
            return ok
        }

        override fun replaceText(
            start: Int,
            end: Int,
            text: CharSequence,
            newCursorPosition: Int,
            textAttribute: TextAttribute?,
        ): Boolean {
            if (WdEnterText.hasEnter(text)) {
                return replaceTextWithEnter(start, end, text, newCursorPosition, textAttribute)
            }
            val ok = withInternalEdit {
                super.replaceText(start, end, text, newCursorPosition, textAttribute)
            }
            settle("replace")
            return ok
        }

        override fun closeConnection() {
            // 输入法连接被系统关闭时，不能把 composing 状态永久卡住。
            WdIme.composing = false
            settle("close")
            super.closeConnection()
        }

        /** 语音 / 手写 / 候选一类输入法会读它来改前面已经上屏的字。 */
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
            val editable = hiddenInput.text ?: return null
            return ExtractedText().apply {
                text = if ((flags and InputConnection.GET_TEXT_WITH_STYLES) != 0) {
                    editable
                } else {
                    editable.toString()
                }
                startOffset = 0
                partialStartOffset = -1
                partialEndOffset = -1
                selectionStart = Selection.getSelectionStart(editable)
                selectionEnd = Selection.getSelectionEnd(editable)
                this.flags = ExtractedText.FLAG_SINGLE_LINE
            }
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            // 软键盘上的"回车 / 搜索 / 完成"
            // 不经过文本/组字判断，固定走 Linux Enter 键事件。
            finishCompositionForEnter("editorAction")
            sendEnter("editorAction=$editorAction")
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
            if (event.keyCode == KeyEvent.KEYCODE_ENTER ||
                event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                // 只把 DOWN 合成一对 down/up；不少输入法紧接着还会送 UP，不能重复发。
                if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_MULTIPLE) {
                    finishCompositionForEnter("keyEvent")
                    sendEnter("keyEvent")
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_MULTIPLE) {
                event.characters?.let { deliver(it, "multiple") }
                if (WdModLocks.any) releaseLock()
                return true
            }
            // 输入法转交的 Ctrl/Alt/Meta 组合键与 CapsLock 必须走 evdev；
            // 不能因为 isPrintingKey 把 Ctrl+C 变成普通字符 'c'。
            if (WdKeyPolicy.bypassesComposing(event.keyCode, event.metaState)) {
                WdKeyInput.sendRawEvent(runtime, event)
                return true
            }
            val ch = charOf(event)
            if (ch != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    deliver(ch, "keyevent")
                    if (WdModLocks.any) releaseLock()
                }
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
            if (WdEnterText.hasEnter(text)) {
                for (segment in WdEnterText.split(text)) {
                    if (segment.enter) {
                        finishCompositionForEnter(source)
                        sendEnter(source)
                    } else {
                        deliverPlain(segment.text.orEmpty(), source)
                    }
                }
                return
            }
            deliverPlain(text, source)
        }

        private fun deliverPlain(text: String, source: String) {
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

        private fun sendText(text: String) {
            if (text.isEmpty()) return
            sendTextPayload(text)
        }
    }
}
