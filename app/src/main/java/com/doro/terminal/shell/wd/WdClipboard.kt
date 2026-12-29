package com.doro.terminal.shell.wd

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import java.nio.charset.StandardCharsets

/**
 * 剪贴板桥：安卓系统剪贴板 ↔ 桌面（WD / anland 协议）。
 *
 * 对应上游 anland-termux `Clipboard.java`：
 *   - 桌面 → 安卓：原生事件线程收到 OUTPUT_TYPE_CLIPBOARD，回调
 *     [nativeSetClipboardText]（方法名和签名必须与 wd_bridge.c 里
 *     GetMethodID("nativeSetClipboardText", "(Ljava/lang/String;)V") 一致）。
 *   - 安卓 → 桌面：监听 OnPrimaryClipChangedListener，变化时把文本以
 *     INPUT_TYPE_CLIPBOARD 发给 producer。
 *   - 会话起来时做一次初始同步。
 */
class WdClipboard(
    private val context: Context,
    private val sessionId: Long = 0,
) {

    private val cm: ClipboardManager? =
        context.getSystemService(ClipboardManager::class.java)

    /** 上一次双向同步的文本，用来跳过自己写回去产生的回声。 */
    @Volatile private var lastText: String? = null
    @Volatile private var listening = false

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { pushToGuest() }

    /** 原生事件线程调用：桌面 → 安卓。 */
    @Suppress("unused")
    fun nativeSetClipboardText(text: String) {
        val manager = cm ?: return
        if (text.isEmpty()) return
        lastText = text
        manager.setPrimaryClip(ClipData.newPlainText("HuskWD", text))
        Log.i(TAG, "剪贴板：桌面 → 安卓 ${text.length} 字")
    }

    fun startListening() {
        val manager = cm ?: return
        if (listening) return
        manager.addPrimaryClipChangedListener(listener)
        listening = true
    }

    fun stopListening() {
        val manager = cm ?: return
        if (!listening) return
        manager.removePrimaryClipChangedListener(listener)
        listening = false
    }

    /**
     * 安卓 → 桌面。
     *
     * 触发点有三个：[reason] 只是日志前缀：
     *   - `初始同步`：会话刚连上（[attachSurface] 之后）；
     *   - `activityResumed` / `windowFocusGained`：应用回到前台。
     *
     * 为什么必须补前台那两处：Android 10+ 不允许非前台应用读剪贴板，
     * 用户「在外面复制 → 回到桌面」这条路上，监听器会在后台被拒，
     * 只有等窗口重新拿到焦点才读得到。
     */
    fun syncToGuest(reason: String = "initial sync") {
        val text = currentText() ?: return
        if (text == lastText) return
        if (!WdBridge.isConnected(sessionId)) return
        lastText = text
        WdBridge.sendClipboard(text.toByteArray(StandardCharsets.UTF_8), sessionId)
        Log.i(TAG, "剪贴板：$reason 安卓 → 桌面 ${text.length} 字")
    }

    private fun pushToGuest() {
        val text = currentText() ?: return
        if (text == lastText) return
        lastText = text
        if (!WdBridge.isConnected(sessionId)) return
        WdBridge.sendClipboard(text.toByteArray(StandardCharsets.UTF_8), sessionId)
        Log.i(TAG, "剪贴板：安卓 → 桌面 ${text.length} 字")
    }

    private fun currentText(): String? {
        val clip = runCatching { cm?.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0)?.text?.toString()
    }

    private companion object {
        const val TAG = "LinuxHubWD"
    }
}
