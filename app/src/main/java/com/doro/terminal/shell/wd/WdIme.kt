package com.doro.terminal.shell.wd

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Selection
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
 * 手机系统输入法（软键盘 / 语音 / 手写）与让路给外部输入法的外接硬键盘 →
 * anland `INPUT_TYPE_TEXT_INPUT`。
 *
 * 同步内核照 SuperTurtleDev/anland v5 的 `SystemIME.java`：
 *   - 1x1 隐藏 EditText 只当输入法锚点；
 *   - `Forwarding` 按**每一次 InputConnection 调用**算增量：维护一个组字跟踪
 *     `composingTrack`，`setComposingText` 只在本次组字内做前后缀 diff，
 *     `commitText` 相等走快路径、否则退组字再发文本，`deleteSurroundingText`
 *     按实际删掉的字数发退格——不再用 TextWatcher 对整段文本做前缀 diff
 *     （那个做法在 IME 一次批量改多处时会重复/错位，`【】(){}` 之后的重复就是它）；
 *   - 编辑键（Enter/退格/Delete/Tab/Esc/方向/数字）直接走 evdev，不当文本；
 *   - `canSendImeInput()` 闸门：连接必须是当前连接、锚点有焦点、窗口有焦点。
 *
 * 与上游唯一的差别（208 留给安卓语音/手写的能力）：锚点是**真实 Editable**
 * （BaseInputConnection(target, true) + getEditable() = 锚点文本），
 * getTextBeforeCursor / getSurroundingText / getExtractedText 读到的都是真实上文，
 * 语音和手写才能「回读 + 改前面已经上屏的字」。
 *
 * 外接硬键盘（210 起）照 Termux:X11 的「输入法优先、不收回落」：桌面有焦点时锚点
 * 常驻焦点（[armForHardwareIme]，不弹软键盘），输入法会话活着时普通打字键在
 * `WdKeyRouter.shouldIntercept` 让路，输入法组字后同样从这里（commitText /
 * setComposingText）→ `WdBridge.textInput` 进 guest；输入法不收的键才回落
 * `WdKeyInput.send` 的 evdev 直通（照 Anland 的 forwardKeyToLinux），回落时仍调
 * [onHardwareKey] 把这里的组字跟踪作废，避免下一次 commit 的退格删错位置。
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

        /** 输入法当前是否在组字（日志/诊断用）。 */
        @Volatile
        var composing: Boolean = false

        /** 输入法锚点此刻是否持有焦点。 */
        @Volatile
        var anchorFocused: Boolean = false

        /** 组合键按下/抬起要分时发送，不能占住输入法线程。 */
        private val emitExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "wd-key-emit").apply { isDaemon = true }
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
         * 桌面窗口拿到焦点时调用：把 WdIme 的 1x1 锚点拿住焦点（不弹软键盘），让
         * Android 输入法会话常驻。
         *
         * 对应 Termux:X11 `LorieView.onWindowFocusChanged` 里的 `requestFocus()`：
         * 视图一直有焦点 + 一直提供 InputConnection，输入法才是「会话在、窗口不显示」
         * 的状态；硬键盘「先给输入法」那条路（`WdKeyRouter.shouldIntercept` 的让路）
         * 只有会话活着才成立。showSoftInput 仍然只由 [showForHost] 负责。
         */
        fun armForHardwareIme() {
            val live = synchronized(instances) { instances.values.mapNotNull { it.get() } }
            live.forEach { ime -> ime.host.post { ime.armAnchor() } }
        }

        /** 桌面隐藏 / 离开桌面页：把锚点焦点放掉，输入法会话让回给其它页面。 */
        fun disarmForHardwareIme() {
            val live = synchronized(instances) { instances.values.mapNotNull { it.get() } }
            live.forEach { it.disarmAnchor() }
        }

        /**
         * 硬键盘能不能先交给 Android 输入法（`WdKeyRouter.shouldIntercept` 的让路判据）：
         * 设置开着（[WdSettings.hardwareKbdUseIme]）+ 输入法会话活着（连接在、锚点挂着、
         * 锚点有焦点、窗口有焦点）。任一条不满足 → 全部回落 evdev，等于 Anland 原样。
         */
        fun hardwareImeReady(): Boolean {
            val live = synchronized(instances) { instances.values.mapNotNull { it.get() } }
            return live.any { it.isHardwareImeSessionReady() }
        }

        /**
         * 输入法此刻是否真的在组字（锚点里有 preedit）：给 `WdKeyRouter` 判「编辑 /
         * 导航键要不要让路」用。只读 @Volatile 镜像 [composing]，不在无障碍线程上
         * 碰 UI 线程的 Editable。
         */
        fun isComposingNow(): Boolean = composing

        /** 系统软键盘此刻是否真的显示着（点按弹键盘的判据）。 */
        fun imeVisible(): Boolean {
            // WindowInsets.Type / isVisible 是 API 30 才加的；Android 11 及以下没有
            // 这个查询接口，按未显示处理。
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
         * 软键盘收起 / 窗口失焦 / 桌面退出时调用：作废未提交的组字跟踪、抬起输入法
         * 按着还没抬的键。文本本身保留在锚点里（组字期间已实时发给 guest），只去掉
         * 组字 span。
         */
        fun cancelComposing(reason: String) {
            val live = synchronized(instances) { instances.values.mapNotNull { it.get() } }
            live.forEach { it.resetTransportInput(reason) }
            composing = false
            if (live.isEmpty()) Log.i(TAG_IME, "cancelComposing[$reason] no-instance")
        }

        /**
         * 硬键盘（或键条）直接往 guest 发 evdev 时调用：guest 的光标/文本已被另一条
         * 道改过，软键盘这边的组字跟踪和「\b 打在尾部」的假设都失效了，必须作废，
         * 否则下一次 commit 的退格会删到别的地方去。
         */
        fun onHardwareKey() {
            val live = synchronized(instances) { instances.values.mapNotNull { it.get() } }
            live.forEach { it.resetTransportInput("hardware-key") }
            composing = false
        }

        private const val EVDEV_BACKSPACE = 14
        private const val EVDEV_FORWARD_DEL = 111
    }

    /** evdev 键码（linux/input-event-codes.h）：软键盘编辑键直接走这条。 */
    private val EVDEV_ESC = 1
    private val EVDEV_TAB = 15
    private val EVDEV_ENTER = 28
    private val EVDEV_UP = 103
    private val EVDEV_LEFT = 105
    private val EVDEV_RIGHT = 106
    private val EVDEV_DOWN = 108
    private val EVDEV_DELETE = 111

    private val stateLock = Any()

    /** 本次组字已经实时发到 guest 的文本（对应上游 SystemIME.composing）。 */
    private val composingTrack = StringBuilder()

    /** 软键盘 sendKeyEvent 按下/抬起配对账本（KeyIdentity → evdev）。 */
    private val forwardedSoftKeys = LinkedHashMap<Long, Int>()

    /** 当前输入法会话用的连接（对应上游 SystemIME.activeConnection）。 */
    @Volatile
    private var activeConnection: Forwarding? = null

    /** 自己改锚点 Editable 时临时计数，保证不会和任何监听重入。 */
    private var internalEditDepth: Int = 0

    private val context: Context = host.context

    private val hiddenInput: EditText = object : EditText(context) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            super.onCreateInputConnection(outAttrs)
            // 新连接：旧连接的按键账本 / 组字跟踪全部作废（文本保留在锚点里，回读不断）。
            resetTransportInput("new-connection")
            val conn = Forwarding(this)
            activeConnection = conn
            return conn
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

    private inline fun <T> withInternalEdit(block: () -> T): T {
        internalEditDepth++
        try {
            return block()
        } finally {
            internalEditDepth--
        }
    }

    private fun isEditableComposing(editable: Editable? = hiddenInput.text): Boolean {
        if (editable == null) return false
        return BaseInputConnection.getComposingSpanStart(editable) >= 0
    }

    /**
     * 作废软键盘这条道的「尾部增量」状态：抬起输入法按住的键、清掉组字跟踪、
     * 把锚点里的组字 span 去掉（文本保留，因为它已经实时发给 guest 了）。
     * 对应上游 SystemIME.resetTransportInput()。
     */
    private fun resetTransportInput(reason: String) {
        synchronized(stateLock) {
            val held = forwardedSoftKeys.values.toList()
            forwardedSoftKeys.clear()
            for (evdev in held) {
                WdKeyInput.sendRawSequenced(runtime, evdev, false)
            }
            val hadComposing = composingTrack.isNotEmpty()
            composingTrack.setLength(0)
            WdIme.composing = false
            val ed = hiddenInput.text
            if (ed != null && BaseInputConnection.getComposingSpanStart(ed) >= 0) {
                withInternalEdit { BaseInputConnection.removeComposingSpans(ed) }
            }
            if (hadComposing || held.isNotEmpty()) {
                Log.i(TAG_IME, "resetTransportInput[$reason] composing=$hadComposing held=${held.size}")
            }
        }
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
        resetTransportInput("detach")
        (hiddenInput.parent as? ViewGroup)?.removeView(hiddenInput)
        anchorFocused = false
        if (target === hiddenInput) target = null
    }

    /** 设置页开关「外接键盘使用系统输入法」（Termux:X11 `hardwareKbdScancodesWorkaround`）。 */
    private fun hardwareImeEnabled(): Boolean =
        WdSettings.hardwareKbdUseIme(
            context.getSharedPreferences(
                context.packageName + "_preferences",
                Context.MODE_PRIVATE,
            )
        )

    /** 输入法会话活着：当前连接在、锚点挂在窗口上、锚点有焦点、窗口有焦点。 */
    private fun isHardwareImeSessionReady(): Boolean =
        hardwareImeEnabled() &&
            activeConnection != null &&
            hiddenInput.isAttachedToWindow &&
            hiddenInput.hasFocus() &&
            hiddenInput.hasWindowFocus()

    /**
     * 拿住锚点焦点（不弹软键盘）。对应 Termux:X11 的 LorieView 一直持有焦点：
     * 输入法会话常驻，硬键才会先送给 Android 输入法。
     * 窗口还没焦点（后台 / 锁屏）时什么都不做，等下一次 onWindowFocusChanged 再来。
     */
    private fun armAnchor() {
        if (!hiddenInput.isAttachedToWindow && !attachAnchor()) return
        if (!hiddenInput.hasWindowFocus()) return
        if (hiddenInput.hasFocus()) return
        val ok = hiddenInput.requestFocus()
        Log.i(
            TAG_IME,
            "armAnchor attached=${hiddenInput.isAttachedToWindow} focused=${hiddenInput.hasFocus()} ok=$ok",
        )
    }

    /** 桌面隐藏 / 离开桌面页：把锚点焦点放掉。 */
    private fun disarmAnchor() {
        if (hiddenInput.hasFocus()) {
            hiddenInput.clearFocus()
            Log.i(TAG_IME, "disarmAnchor")
        }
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
        resetTransportInput("soft-keyboard-hide")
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
     * 逐条发按键，每条之间留间隔。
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
                // 走**和键条按键完全相同**的那条路（WdKeyInput.sendRaw），不直接碰 WdBridge。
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
     * 增量出口：`\b` × eraseCodePoints + text，一条 TEXT_INPUT 消息发进 guest。
     *
     * 退格与文本走同一条 anland TEXT_INPUT 队列（guest 的 text_keysym 把 '\b' 映射成
     * BackSpace），次序不会跟 evdev 键盘通道互抢；208 实测语音/手写回读就是靠这条。
     */
    private fun sendDelta(eraseCodePoints: Int, text: String) {
        if (eraseCodePoints <= 0 && text.isEmpty()) return
        val payload = buildString(eraseCodePoints + text.length) {
            repeat(eraseCodePoints) { append('\b') }
            append(text)
        }
        val rc = WdBridge.textInput(payload.toByteArray(Charsets.UTF_8), runtime.sessionId)
        if (rc != 0) Log.w(TAG_IME, "textInput rc=$rc len=${payload.length}")
    }

    /** 文本里夹换行时按段拆：文字段走 textInput，换行固定发 Linux Enter（evdev 28）。 */
    private fun sendTextWithEnter(eraseCodePoints: Int, text: String, source: String) {
        var pendingErase = eraseCodePoints
        for (segment in WdEnterText.split(text)) {
            if (segment.enter) {
                if (pendingErase > 0) {
                    sendDelta(pendingErase, "")
                    pendingErase = 0
                }
                Log.i(TAG_IME, "$source newline -> enter evdev=28")
                WdKeyInput.sendEnter(runtime)
            } else {
                val chunk = segment.text.orEmpty()
                if (pendingErase > 0 || chunk.isNotEmpty()) {
                    Log.i(TAG_IME, "$source text erase=$pendingErase add=\"${chunk.take(24)}\"")
                    sendDelta(pendingErase, chunk)
                    pendingErase = 0
                }
            }
        }
        if (pendingErase > 0) sendDelta(pendingErase, "")
    }

    /**
     * 输入法 → guest。
     *
     * 输入法眼里的「输入框」就是锚点 EditText 自己：真实文本、选区、组字区间都在它身上
     * （`getEditable()` 指到锚点自己的 Editable），所以语音/手写的
     * getTextBeforeCursor / getSurroundingText / getExtractedText 读到的都是真值。
     *
     * 往 guest 发什么**不再看整段文本的 diff**，而是每条 InputConnection 调用各自算：
     *   commitText      → 与当前组字相等只清跟踪；否则退组字 + 发文本
     *   setComposingText→ 只在本次组字内做前后缀 diff（退改动的尾巴 + 发新尾巴）
     *   setComposingRegion → 用锚点上被标成组字的区间重新 seed 组字跟踪
     *   deleteSurroundingText → 按实际删掉的字数发退格（前向删除发 Delete 键）
     *   sendKeyEvent    → 编辑键直接 evdev；可打印字符写锚点 + 文本通道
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

        /**
         * 输入法这一路的闸门（对应上游 SystemIME.canSendImeInput）：
         * 连接必须还是当前这条，锚点挂在窗口上、有焦点，窗口也有焦点。
         * 不满足就吞掉这次调用，不能拿旧连接往 guest 里灌字。
         */
        private fun canSendImeInput(): Boolean {
            if (activeConnection !== this) return false
            val ok = hiddenInput.isAttachedToWindow &&
                hiddenInput.hasFocus() &&
                hiddenInput.hasWindowFocus()
            if (!ok) {
                Log.i(
                    TAG_IME,
                    "ime gate blocked attached=${hiddenInput.isAttachedToWindow} " +
                        "focus=${hiddenInput.hasFocus()} window=${hiddenInput.hasWindowFocus()}",
                )
            }
            return ok
        }

        override fun closeConnection() {
            // 先让基类走 finishComposingText（会回到我们的 override 清状态），再整体复位。
            super.closeConnection()
            if (activeConnection === this) {
                resetTransportInput("close-connection")
                activeConnection = null
            }
        }

        // ── 文本类 ───────────────────────────────────────────────────────────

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!canSendImeInput()) return true
            val s = text?.toString().orEmpty()
            Log.i(TAG_IME, "commitText=\"${s.take(32)}\" len=${s.length} lock=${WdModLocks.any}")
            if (WdEnterText.hasEnter(s)) return commitWithEnter(s, newCursorPosition)
            if (WdModLocks.any) {
                WdIme.composing = false
                composingTrack.setLength(0)
                deliver(delta(s), "commit")
                // 这一次输入（commit）就是这把锁的全部作用范围：发完即弹起。
                releaseLock()
                return true
            }
            // 上游快路径：commit 只是把当前组字原样定稿——组字期间已发过，不再重发。
            if (composingTrack.isNotEmpty() && composingTrack.toString() == s) {
                composingTrack.setLength(0)
                WdIme.composing = false
                return withInternalEdit { super.commitText(s, newCursorPosition) }
            }
            val eraseCp = composingTrack.codePointCount(0, composingTrack.length)
            composingTrack.setLength(0)
            WdIme.composing = false
            val ok = withInternalEdit { super.commitText(s, newCursorPosition) }
            if (eraseCp > 0 || s.isNotEmpty()) {
                Log.i(TAG_IME, "commit -> erase=$eraseCp add=\"${s.take(24)}\" len=${s.length}")
                sendDelta(eraseCp, s)
            }
            return ok
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!canSendImeInput()) return true
            val s = text?.toString().orEmpty()
            Log.i(TAG_IME, "setComposing=\"${s.take(32)}\" lock=${WdModLocks.any}")
            if (WdEnterText.hasEnter(s)) return commitWithEnter(s, newCursorPosition)
            if (WdModLocks.any) {
                WdIme.composing = false
                deliver(delta(s), "composing")
                return true
            }
            val ok = withInternalEdit { super.setComposingText(s, newCursorPosition) }
            replaceComposing(s)
            // 以锚点里真实的组字 span 为准（BaseInputConnection.setComposingText 会打上），
            // 不只看 composingTrack：输入法清掉 preedit 后这里必须跟着变 false。
            WdIme.composing = isEditableComposing()
            return ok
        }

        override fun finishComposingText(): Boolean {
            if (WdModLocks.any) {
                // 锁着修饰键时组字内容已经在 setComposingText 里按组合键发过；
                // 组字结束就释放锁，否则下一个字还带着 Ctrl。
                WdIme.composing = false
                composingTrack.setLength(0)
                releaseLock()
                return true
            }
            // 定稿：组字跟踪清空，已发到 guest 的文字保持不动。
            val had = composingTrack.isNotEmpty()
            composingTrack.setLength(0)
            WdIme.composing = false
            val ok = withInternalEdit { super.finishComposingText() }
            if (had) Log.i(TAG_IME, "finishComposing (kept on guest)")
            return ok
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            val a = minOf(start, end).coerceAtLeast(0)
            val b = maxOf(start, end).coerceAtLeast(0)
            val ok = withInternalEdit { super.setComposingRegion(start, end) }
            composingTrack.setLength(0)
            val ed = hiddenInput.text
            if (ed != null && a < b && b <= ed.length) {
                // IME 把已经上屏的文本重新标成组字区（比如退格后又来改词尾）：
                // 用锚点里这段文字重新 seed 组字跟踪，下一次 setComposingText 的
                // 前缀 diff 才会先退掉旧尾巴，不会把 "shado"+"shad" 变成 "shadoshad"。
                composingTrack.append(ed, a, b)
            }
            WdIme.composing = isEditableComposing()
            Log.i(TAG_IME, "setComposingRegion($start,$end) seed=\"${composingTrack.take(24)}\"")
            return ok
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (!canSendImeInput() || beforeLength < 0 || afterLength < 0) return true
            return deleteAroundCursor(beforeLength, afterLength, inCodePoints = false)
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            if (!canSendImeInput() || beforeLength < 0 || afterLength < 0) return true
            return deleteAroundCursor(beforeLength, afterLength, inCodePoints = true)
        }

        /**
         * 按 AOSP `deleteSurroundingText` 的同一套语义（选区扩展包含组字区）算出
         * 光标前后各会删掉几个字，再发对应数量的退格 / Delete 键。
         */
        private fun deleteAroundCursor(beforeLength: Int, afterLength: Int, inCodePoints: Boolean): Boolean {
            val ed = hiddenInput.text ?: return false
            val oldText = ed.toString()
            val oldLen = oldText.length
            val (a, b) = selectionBounds(ed)
            val beforeCp: Int
            val afterCp: Int
            if (inCodePoints) {
                beforeCp = if (a > 0) minOf(beforeLength, oldText.codePointCount(0, a)) else 0
                afterCp = if (b < oldLen) minOf(afterLength, oldText.codePointCount(b, oldLen)) else 0
            } else {
                val beforeStart = maxOf(0, a - beforeLength)
                beforeCp = if (a > beforeStart) {
                    oldText.substring(beforeStart, a).let { it.codePointCount(0, it.length) }
                } else 0
                val afterEnd = minOf(oldLen, b + afterLength)
                afterCp = if (afterEnd > b) {
                    oldText.substring(b, afterEnd).let { it.codePointCount(0, it.length) }
                } else 0
            }
            val ok = withInternalEdit {
                if (inCodePoints) super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                else super.deleteSurroundingText(beforeLength, afterLength)
            }
            Log.i(
                TAG_IME,
                "delete before=$beforeLength after=$afterLength cp=$inCodePoints -> " +
                    "beforeCp=$beforeCp afterCp=$afterCp ok=$ok",
            )
            if (beforeCp > 0) sendDelta(beforeCp, "")
            for (i in 0 until afterCp) tapKey(EVDEV_DELETE)
            return ok
        }

        /** 选区范围，按 AOSP deleteSurroundingText 的语义扩展到包含组字区间。 */
        private fun selectionBounds(ed: Editable): Pair<Int, Int> {
            val s = Selection.getSelectionStart(ed)
            val e = Selection.getSelectionEnd(ed)
            var a = minOf(s, e).coerceAtLeast(0)
            var b = maxOf(s, e).coerceAtLeast(0)
            val ca = BaseInputConnection.getComposingSpanStart(ed)
            val cb = BaseInputConnection.getComposingSpanEnd(ed)
            if (ca != -1 && cb != -1) {
                val lo = minOf(ca, cb)
                val hi = maxOf(ca, cb)
                if (lo < a) a = lo
                if (hi > b) b = hi
            }
            return a to b
        }

        override fun replaceText(
            start: Int,
            end: Int,
            text: CharSequence,
            newCursorPosition: Int,
            textAttribute: TextAttribute?,
        ): Boolean {
            if (!canSendImeInput()) return true
            val s = text.toString()
            val ed = hiddenInput.text ?: return false
            val oldLen = ed.length
            val a = start.coerceIn(0, oldLen)
            val b = end.coerceIn(a, oldLen)
            val replacedCp = ed.subSequence(a, b).toString().let { it.codePointCount(0, it.length) }
            val composingCp = composingTrack.codePointCount(0, composingTrack.length)
            composingTrack.setLength(0)
            WdIme.composing = false
            // 被替换的区间如果一直顶到末尾（典型：整个组字区或选区就在尾部），
            // 它的字数就是要先退掉的退格数；否则只退得掉当前组字跟踪。
            val eraseCp = if (b == oldLen) maxOf(composingCp, replacedCp) else composingCp
            var ok = false
            withInternalEdit {
                BaseInputConnection.removeComposingSpans(ed)
                Selection.setSelection(ed, a, b)
                ok = super.commitText(s, newCursorPosition)
            }
            Log.i(TAG_IME, "replaceText($start,$end) erase=$eraseCp add=\"${s.take(24)}\"")
            if (WdEnterText.hasEnter(s)) sendTextWithEnter(eraseCp, s, "replace")
            else sendDelta(eraseCp, s)
            return ok
        }

        /**
         * 输入法看到的 buffer 必须是锚点自己的 Editable。
         * 默认实现给的是 BaseInputConnection 内部那个空壳——输入法问「光标前面有
         * 什么字」永远拿到空，语音/手写整理文字就全废。
         */
        override fun getEditable(): Editable = hiddenInput.text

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
            // 软键盘上的"回车 / 搜索 / 完成"：不经文本/组字判断，固定走 Linux Enter。
            if (!canSendImeInput()) return true
            finishComposingForEnter("editorAction")
            sendEnterToGuest("editorAction=$editorAction")
            return true
        }

        // ── 按键类 ───────────────────────────────────────────────────────────

        /**
         * 输入法直接发按键事件。
         *
         * 照上游 SystemIME.sendKeyEvent：
         *   Enter/DEL/FORWARD_DEL/Tab/Esc/方向/数字 → 直接 evdev（down/up 按账本配对）；
         *   退格同步裁剪锚点，其它键作废组字跟踪（光标会动，尾部假设失效）；
         *   可打印字符 → 写锚点 Editable + 文本通道（语音回读保持一致）；
         *   其余 → 交回系统（会经窗口回调走硬键盘那条 evdev 道）。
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
            if (!canSendImeInput()) return true
            val kc = event.keyCode
            if (kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                // 只把 DOWN 合成一对 down/up；不少输入法紧接着还会送 UP，不能重复发。
                if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_MULTIPLE) {
                    finishComposingForEnter("keyEvent")
                    sendEnterToGuest("keyEvent")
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
            if (WdKeyPolicy.bypassesComposing(kc, event.metaState)) {
                WdKeyInput.sendRawEvent(runtime, event)
                return true
            }
            val evdev = toEvdevKey(kc)
            if (evdev != 0) return forwardImeKey(event, evdev)
            val ch = charOf(event)
            if (ch != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (WdModLocks.any) {
                        deliver(ch, "keyevent")
                        releaseLock()
                    } else {
                        shadowInsert(ch)
                        sendDelta(0, ch)
                    }
                }
                return true
            }
            WdKeyInput.sendRawEvent(runtime, event)
            return true
        }

        /** 上游 SystemIME.toEvdevKey：这些键由 IME 当按键发过来时直接走 evdev。 */
        private fun toEvdevKey(keyCode: Int): Int = when {
            keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                WdKeyInput.keyCodeToEvdev(keyCode)
            keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER -> EVDEV_ENTER
            keyCode == KeyEvent.KEYCODE_DEL -> EVDEV_BACKSPACE
            keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> EVDEV_DELETE
            keyCode == KeyEvent.KEYCODE_TAB -> EVDEV_TAB
            keyCode == KeyEvent.KEYCODE_ESCAPE -> EVDEV_ESC
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> EVDEV_LEFT
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> EVDEV_RIGHT
            keyCode == KeyEvent.KEYCODE_DPAD_UP -> EVDEV_UP
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> EVDEV_DOWN
            else -> 0
        }

        private fun trimLastCodePoint(sb: StringBuilder) {
            if (sb.isEmpty()) return
            val cut = Character.offsetByCodePoints(sb, sb.length, -1).coerceAtLeast(0)
            sb.setLength(cut)
        }

        private fun keyIdentity(e: KeyEvent): Long {
            val key: Int = if (e.scanCode > 0) e.scanCode else -1 - e.keyCode
            return (e.deviceId.toLong() shl 32) or (key.toLong() and 0xffffffffL)
        }

        private fun forwardImeKey(event: KeyEvent, evdev: Int): Boolean {
            val id = keyIdentity(event)
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount > 0) return true
                    val alreadyHeld = forwardedSoftKeys.containsValue(evdev)
                    forwardedSoftKeys[id] = evdev
                    if (!alreadyHeld) WdKeyInput.sendRawSequenced(runtime, evdev, true)
                    applyKeyShadow(event.keyCode)
                }
                KeyEvent.ACTION_UP -> {
                    val held = forwardedSoftKeys.remove(id)
                    if (held != null && !forwardedSoftKeys.containsValue(held)) {
                        WdKeyInput.sendRawSequenced(runtime, held, false)
                    }
                    if (held != null) {
                        if (held == EVDEV_BACKSPACE) {
                            // 退格：按上游 recordBackspace 只裁掉组字跟踪的最后一个字。
                            trimLastCodePoint(composingTrack)
                            WdIme.composing = composingTrack.isNotEmpty()
                        } else {
                            // 光标/文本位置会变：尾部组字假设失效。
                            composingTrack.setLength(0)
                            WdIme.composing = false
                        }
                    }
                }
            }
            return true
        }

        /** 让锚点 Editable 跟 IME 的按键意图保持一致（只影响回读，不影响已发给 guest 的）。 */
        private fun applyKeyShadow(keyCode: Int) {
            val ed = hiddenInput.text ?: return
            val rawStart = Selection.getSelectionStart(ed)
            val rawEnd = Selection.getSelectionEnd(ed)
            val a = minOf(rawStart, rawEnd).coerceAtLeast(0).coerceAtMost(ed.length)
            val b = maxOf(rawStart, rawEnd).coerceAtLeast(0).coerceAtMost(ed.length)
            when (keyCode) {
                KeyEvent.KEYCODE_DEL -> withInternalEdit {
                    if (b > a) {
                        ed.delete(a, b)
                    } else if (a > 0) {
                        val start = Character.offsetByCodePoints(ed, a, -1).coerceAtLeast(0)
                        ed.delete(start, a)
                    }
                }
                KeyEvent.KEYCODE_FORWARD_DEL -> withInternalEdit {
                    if (b > a) {
                        ed.delete(a, b)
                    } else if (b < ed.length) {
                        val end = Character.offsetByCodePoints(ed, b, 1).coerceAtMost(ed.length)
                        ed.delete(b, end)
                    }
                }
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                    shadowReplaceSelection(
                        ed, a, b,
                        ('0' + (keyCode - KeyEvent.KEYCODE_0)).toString(),
                    )
                KeyEvent.KEYCODE_DPAD_LEFT -> withInternalEdit {
                    if (a != b) Selection.setSelection(ed, a)
                    else if (a > 0) {
                        Selection.setSelection(ed, Character.offsetByCodePoints(ed, a, -1).coerceAtLeast(0))
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> withInternalEdit {
                    if (a != b) Selection.setSelection(ed, b)
                    else if (b < ed.length) {
                        Selection.setSelection(ed, Character.offsetByCodePoints(ed, b, 1).coerceAtMost(ed.length))
                    }
                }
                else -> Unit // ESC / Tab / 上下：不动锚点文本
            }
        }

        private fun shadowInsert(ch: String) {
            val ed = hiddenInput.text ?: return
            val rawStart = Selection.getSelectionStart(ed)
            val rawEnd = Selection.getSelectionEnd(ed)
            val a = minOf(rawStart, rawEnd).coerceAtLeast(0).coerceAtMost(ed.length)
            val b = maxOf(rawStart, rawEnd).coerceAtLeast(0).coerceAtMost(ed.length)
            shadowReplaceSelection(ed, a, b, ch)
        }

        private fun shadowReplaceSelection(ed: Editable, a: Int, b: Int, text: String) {
            withInternalEdit {
                ed.replace(a, b, text)
                Selection.setSelection(ed, (a + text.length).coerceAtMost(ed.length))
            }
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

        /**
         * 输入法把回车塞进一段文字（如 "\\n" 或 "a\\nb"）时按顺序拆成文字 + 回车。
         * 有修饰键锁时文字段走组合键、换行仍走 evdev 回车。
         */
        private fun commitWithEnter(s: String, newCursorPosition: Int): Boolean {
            if (WdModLocks.any) {
                WdIme.composing = false
                composingTrack.setLength(0)
                for (segment in WdEnterText.split(s)) {
                    if (segment.enter) {
                        sendEnterToGuest("commit-newline")
                    } else {
                        val chunk = segment.text.orEmpty()
                        if (chunk.isNotEmpty()) deliver(delta(chunk), "commit")
                    }
                }
                releaseLock()
                return true
            }
            val eraseCp = composingTrack.codePointCount(0, composingTrack.length)
            composingTrack.setLength(0)
            WdIme.composing = false
            val ok = withInternalEdit { super.commitText(s, newCursorPosition) }
            sendTextWithEnter(eraseCp, s, "commit")
            return ok
        }

        /**
         * 回车前若还有输入法组字没结束：组字文本已经实时发到 guest 了，这里只清
         * 跟踪 + 去掉锚点里的组字 span（文本保留），再发真正的 Enter 键。
         */
        private fun finishComposingForEnter(source: String) {
            composingTrack.setLength(0)
            WdIme.composing = false
            val ed = hiddenInput.text
            if (ed != null && BaseInputConnection.getComposingSpanStart(ed) >= 0) {
                withInternalEdit { super.finishComposingText() }
            }
        }

        /** 软键盘回车的唯一出口：无视组字/文本 diff，固定发 Linux Enter（evdev 28）。 */
        private fun sendEnterToGuest(source: String) {
            Log.i(TAG_IME, "$source -> enter evdev=28")
            WdKeyInput.sendEnter(runtime)
        }

        // ── 组字增量 + 修饰键锁 ───────────────────────────────────────────────

        /**
         * 上游 SystemIME.replaceComposing：只对「本次组字」做前后缀 diff —
         * 前缀相同的部分不动；旧尾巴改成退格；新尾巴发文本。
         */
        private fun replaceComposing(next: String) {
            val (erase, suffix) = WdImeDelta.diff(composingTrack.toString(), next)
            if (erase > 0 || suffix.isNotEmpty()) {
                Log.i(TAG_IME, "composing erase=$erase add=\"${suffix.take(24)}\"")
                sendDelta(erase, suffix)
            }
            composingTrack.setLength(0)
            composingTrack.append(next)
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
                        finishComposingForEnter(source)
                        sendEnterToGuest(source)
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
            sendDelta(0, text)
        }
    }
}
