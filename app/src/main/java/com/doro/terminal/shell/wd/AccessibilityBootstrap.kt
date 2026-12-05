package com.doro.terminal.shell.wd

import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * 无障碍（键盘拦截）的**启动自愈**。
 *
 * 为什么需要：这件东西不在 APK 数据里，而是系统 `Settings.Secure` 的两条记录
 * （`enabled_accessibility_services` 里的条目 + `accessibility_enabled`）。
 * 下面两种情况我们都会被"顶掉"，而系统都不会自己恢复：
 *
 *   1. **覆盖安装后**：条目还留在列表里，但系统没重新 bind —— 表现是"设置里明明
 *      开着，键盘就是不灵，得手动关一下再开"。只写回原值等于空操作，必须**先摘掉
 *      再放回**，逼系统重走一次绑定。
 *   2. **全新初始化 / 后台被系统清理**：条目直接消失，或 `accessibility_enabled`
 *      被置 0 —— 键盘拦截整体失效。
 *
 * 自愈依赖 `WRITE_SECURE_SETTINGS`，该权限只能由 adb/脚本授予（`pm grant`），
 * `scripts/init-device.sh` 已经做了；没授权时这里只打一行可执行的提示，不抛异常。
 */
internal object AccessibilityBootstrap {

    private const val TAG = "LinuxHubBoot"
    private const val SERVICE_CLASS = "com.doro.terminal.shell.wd.KeyInterceptor"

    /** 等一会儿再判定"没连上"：服务与 Activity 谁先起来没有保证。 */
    private const val CONNECT_GRACE_MS = 1500L

    /** 摘掉和放回之间的间隔：系统读设置是异步的，太紧会合并成一次。 */
    private const val REBIND_GAP_MS = 500L

    fun ensureBound(context: Context) {
        runCatching { ensureBoundInner(context) }
            .onFailure { Log.w(TAG, "无障碍自愈失败：$it") }
    }

    private fun ensureBoundInner(context: Context) {
        val me = "${context.packageName}/$SERVICE_CLASS"
        val resolver = context.contentResolver

        val raw = Settings.Secure.getString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()

        // 剔掉"同一个类、包名不对"的历史条目（老版本写死过 .husk 后缀）。
        val list = raw.split(':')
            .filter { it.isNotBlank() }
            .filterNot { it.endsWith("/$SERVICE_CLASS") && it != me }
        val legacyRemoved = list.size != raw.split(':').count { it.isNotBlank() }
        val hasEntry = list.contains(me)
        val others = list.filterNot { it == me }

        var connected = KeyInterceptor.isLaunched()
        if (hasEntry && !connected) {
            Thread.sleep(CONNECT_GRACE_MS)
            connected = KeyInterceptor.isLaunched()
        }
        val a11yOn = Settings.Secure.getInt(
            resolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        ) == 1

        Log.i(
            TAG,
            "无障碍现状 entry=$hasEntry connected=$connected enabled=$a11yOn legacy=$legacyRemoved",
        )

        // 条目在、真的绑上了、总开关开着、也没有历史脏条目 ⇒ 什么都不用做。
        if (hasEntry && connected && a11yOn && !legacyRemoved) return

        runCatching {
            // 1) 先摘掉自己 + 明确打开总开关（摘掉是为了让系统真的重绑一次）
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                others.takeIf { it.isNotEmpty() }?.joinToString(":"),
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Thread.sleep(REBIND_GAP_MS)
            // 2) 再放回去
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                (others + me).joinToString(":"),
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "无障碍自愈：已重绑 $me")
        }.onFailure { failure ->
            if (failure is SecurityException) {
                Log.w(
                    TAG,
                    "无障碍自愈被拒（缺 WRITE_SECURE_SETTINGS），执行一次：" +
                        "adb shell pm grant ${context.packageName} " +
                        "android.permission.WRITE_SECURE_SETTINGS",
                )
            } else {
                throw failure
            }
        }
    }
}
