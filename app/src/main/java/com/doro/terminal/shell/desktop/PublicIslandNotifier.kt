package com.doro.terminal.shell.desktop

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Android 公开的 Live Updates / promoted ongoing 入口。
 *
 * 非 vivo 设备直接复用桌面前台通知，不额外创建一条普通通知；系统支持时
 * 会将其提升为流体云 / 超级岛，不支持时自然退化为普通前台通知。
 * vivo / iQOO 的私有原子岛由 [VivoIslandNotifier] 单独处理。
 */
internal object PublicIslandNotifier {
    /** 系统是否允许本应用发布 promoted ongoing / 流体云通知。 */
    fun canPostPromoted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        return runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            // 部分 36.0 构建没有这个公开方法；反射避免旧系统直接 NoSuchMethodError。
            val method = NotificationManager::class.java.getMethod("canPostPromotedNotifications")
            method.invoke(manager) as Boolean
        }.getOrDefault(false)
    }

    /** 打开系统“上岛 / 优先通知”授权页；不同系统没有该页面时逐级回退。 */
    fun openPromotionSettings(context: Context) {
        val packageName = context.packageName
        val promotion = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appNotifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(promotion) }
            .recoverCatching { context.startActivity(appNotifications) }
            .recoverCatching { context.startActivity(appDetails) }
    }

    fun apply(context: Context, builder: Notification.Builder) {
        if (VivoIslandNotifier.isVivoDevice(context)) return
        builder
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        // HyperOS 3 会把 promoted ongoing 画成普通 Android 岛，反而盖掉小米
        // 超级岛模板；检测到协议可用时只走 miui.focus.param。
        if (XiaomiIslandNotifier.isHyperOsIslandSupported(context)) return
        if (Build.VERSION.SDK_INT >= 36) {
            runCatching { builder.setShortCriticalText("运行中") }
        }
        // API 36.1 才公开 setRequestPromotedOngoing；反射调用避免 36.0 直接链接失败。
        runCatching {
            val method = Notification.Builder::class.java.getMethod(
                "setRequestPromotedOngoing",
                Boolean::class.javaPrimitiveType,
            )
            method.invoke(builder, true)
        }
    }
}
