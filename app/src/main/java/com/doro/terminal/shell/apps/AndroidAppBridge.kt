package com.doro.terminal.shell.apps

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle

/**
 * 安卓应用列表与可见性。
 *
 * 这里只负责“有哪些应用可以放进抽屉”。点开后的真实窗口由
 * [AndroidWindowHost] 通过 Shizuku + 虚拟显示器完成；不再走自由窗口、
 * 分屏或直接把 Activity 拉起到 Android 前台的旧回退。
 */
internal object AndroidAppBridge {

    data class Entry(
        val label: String,
        val packageName: String,
        val component: ComponentName,
        val user: UserHandle,
        val icon: Drawable?,
    )

    /**
     * 系统启动器可见的全部入口。
     *
     * 不做包名去重，也不收起本应用：有些应用本来就有两个 LauncherActivity，
     * 用户之前选进抽屉的也是这些具体入口。这里必须与系统扫描结果一一对应，
     * 否则升级后会突然少掉几项。
     */
    fun list(context: Context): List<Entry> {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return emptyList()
        val profiles = runCatching { launcher.profiles }.getOrNull().orEmpty()
        val self = Process.myUserHandle()
        val ordered = profiles.sortedBy { if (it == self) 0 else 1 }
        val out = ArrayList<Entry>(64)
        for (user in ordered) {
            val activities = runCatching { launcher.getActivityList(null, user) }
                .getOrNull().orEmpty()
            for (info in activities) {
                val entry = runCatching { toEntry(info, user) }.getOrNull() ?: continue
                out += entry
            }
        }
        return out.sortedWith(
            compareBy<Entry>({ it.label.lowercase() }, { it.packageName }, { it.component.flattenToString() })
        )
    }

    private fun toEntry(info: LauncherActivityInfo, user: UserHandle): Entry {
        val label = info.label?.toString()?.trim().orEmpty()
        return Entry(
            label = label.ifEmpty { info.applicationInfo.packageName },
            packageName = info.applicationInfo.packageName,
            component = info.componentName,
            user = user,
            icon = runCatching { info.getBadgedIcon(0) }.getOrNull(),
        )
    }

    /** 这个应用现在还能不能启动（被停用/卸载的条目应从抽屉里移除）。 */
    fun isLaunchable(context: Context, entry: Entry): Boolean = runCatching {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return@runCatching false
        launcher.isPackageEnabled(entry.packageName, entry.user) &&
            launcher.isActivityEnabled(entry.component, entry.user)
    }.getOrDefault(false)
}
