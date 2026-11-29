package com.doro.terminal.shell.display

import android.content.Context
import android.preference.PreferenceManager
import android.util.Log
import com.doro.terminal.shell.wd.WdBridge
import com.doro.terminal.shell.wd.WdRuntime

/**
 * 桌面传输后端的选址。
 *
 * 默认 WD（Wayland 直连）。只有在 WD 原生库不可用、或用户显式选了 X11 时，
 * 才回落到 Lorie X11 —— 回落一定要留日志，不允许静默换路。
 */
object DesktopBackend {
    const val PREF_KEY = "desktopDisplayBackend"
    const val WD = WdRuntime.BACKEND

    /** 仅用于历史标记与日志判断；运行期不再选择它。 */
    const val X11 = "x11"

    private const val TAG = "LinuxHubBackend"

    fun resolve(context: Context): String {
        if (!WdBridge.available) {
            // 不回退 X11：X11 已从启动链移除。这里只把问题说清楚，让上层直接报错。
            Log.e(TAG, "libhusk_wd.so 加载失败，WD 传输层不可用")
        }
        return WD
    }

    fun persist(context: Context, backend: String) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(PREF_KEY, backend)
            .apply()
    }
}
