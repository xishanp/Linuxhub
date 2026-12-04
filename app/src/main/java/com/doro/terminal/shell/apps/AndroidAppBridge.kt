package com.doro.terminal.shell.apps

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle

/**
 * 安卓原生应用接入层。
 *
 * 边界（已核实）：把别的 App 塞进我们自己的窗口里需要 `android.app.ActivityView`，
 * 它不在公开 SDK 里（`javap android.app.ActivityView` 找不到类），并且依赖
 * `android.permission.ACTIVITY_EMBEDDING`（signature|privileged）。我们这种
 * 侧载包拿不到，所以不做「嵌入」，只做系统本来就允许的两种并排形态：
 *
 *  1. 分屏并排：FLAG_ACTIVITY_LAUNCH_ADJACENT（API 24 起公开，零权限）
 *  2. 自由窗口：LauncherApps.startMainActivity + ActivityOptions.setLaunchBounds
 *     （设备必须声明 FEATURE_FREEFORM_WINDOW_MANAGEMENT，没声明就退回 1）
 *
 * 两条路都不改容器、不碰会话，失败也只影响这一次启动。
 */
internal object AndroidAppBridge {

    data class Entry(
        val label: String,
        val packageName: String,
        val component: ComponentName,
        val user: UserHandle,
        val icon: Drawable?,
    )

    /** 桌面里能挑的应用：按 LauncherApps 的可见列表来，和系统启动器一致。 */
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
        // 不列我们自己：LinuxHub 自己也是一个 LauncherActivity，混进去就是"点了跳回主页"。
        val selfPkg = context.packageName
        return out.filterNot { it.packageName == selfPkg }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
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

    /** 设备本身支不支持自由窗口（不是我们说了算）。 */
    fun supportsFreeform(context: Context): Boolean = runCatching {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
    }.getOrDefault(false)

    /** 会不会落到分屏并排：自由窗口不支持，或启动时被系统拒绝。 */
    enum class Mode { FLOATING, SPLIT, FAILED }

    /**
     * @param bounds 目标窗口矩形（屏幕坐标）。null 表示不指定，交给系统。
     */
    fun launch(context: Context, entry: Entry, bounds: Rect? = null): Mode {
        if (bounds != null && supportsFreeform(context)) {
            if (launchFloating(context, entry, bounds)) return Mode.FLOATING
        }
        return if (launchSideBySide(context, entry)) Mode.SPLIT else Mode.FAILED
    }

    /** 分屏并排：把我们和它放同一屏左右。零权限，公开 API。 */
    fun launchSideBySide(context: Context, entry: Entry): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = entry.component
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            )
            setSourceBounds(null)
        }
        val options = ActivityOptions.makeBasic().toBundle()
        context.startActivity(intent, options)
        true
    }.getOrDefault(false)

    /** 自由窗口：给一块屏幕矩形，让系统按窗口摆。 */
    fun launchFloating(context: Context, entry: Entry, bounds: Rect): Boolean = runCatching {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return@runCatching false
        val options = ActivityOptions.makeBasic()
            .setLaunchBounds(bounds)
            .toBundle()
        launcher.startMainActivity(entry.component, entry.user, bounds, options)
        true
    }.getOrDefault(false)

    /** 桌面图标点开：起真实的安卓应用窗口，不做任何嵌入或转发。 */
    /**
     * 桌面图标点开：起真实的安卓应用窗口。
     *
     * 用 [LauncherApps.startMainActivity] 而不是自己拼 ACTION_MAIN Intent：
     * 这是系统启动器用的那条路，profile、任务栈、图标解析都由系统兜。裸 Intent
     * 在部分 ROM 上会被后台启动限制挡住，表现就是"点了没反应"或"跳回上一个 App"。
     */
    fun launchApp(context: Context, flattened: String): Pair<Boolean, String> = runCatching {
        val component = ComponentName.unflattenFromString(flattened)
            ?: return@runCatching false to "组件名解析失败：$flattened"
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return@runCatching false to "没有 LauncherApps 服务"
        val user = runCatching {
            launcher.profiles.firstOrNull { profile ->
                launcher.getActivityList(component.packageName, profile)
                    .any { it.componentName == component }
            }
        }.getOrNull() ?: Process.myUserHandle()
        val options = ActivityOptions.makeBasic().toBundle()
        runCatching {
            launcher.startMainActivity(component, user, null, options)
        }.onFailure { failure ->
            // 有些 ROM 的 LauncherApps 只对默认启动器开放，退回裸 Intent。
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return@runCatching true to "已用备用 Intent 启动（LauncherApps 报：${failure.message}）"
        }
        true to "ok"
    }.getOrElse { false to (it.message ?: it.javaClass.simpleName) }

    /** 这个应用在我们的桌面里能不能点开（停用/被卸载的直接滤掉）。 */
    fun isLaunchable(context: Context, entry: Entry): Boolean = runCatching {
        val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            ?: return@runCatching false
        launcher.isPackageEnabled(entry.packageName, entry.user) &&
            launcher.isActivityEnabled(entry.component, entry.user)
    }.getOrDefault(false)
}
