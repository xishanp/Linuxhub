package com.doro.terminal.shell.desktop

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * Android 公开的 Live Updates / promoted ongoing 入口。
 *
 * 复用桌面前台通知，不额外创建一条普通通知；系统支持时会将其提升为
 * 流体云 / 超级岛 / 原子岛，不支持时自然退化为普通前台通知。
 *
 * 与玄戒工具箱一致：Android 16 (API 36) 也通过
 * `android.requestPromotedOngoing=true` 这个 extra 请求上岛；
 * API 37 才有公开的 `setRequestPromotedOngoing()` 方法。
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
        builder
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (Build.VERSION.SDK_INT >= 36) {
            runCatching { builder.setShortCriticalText(tr(R.string.island_short_running)) }
            // Android 16 没有 setRequestPromotedOngoing()，但系统识别这个公开 extra；
            // 不写它，API 36 的小米/vivo 设备只会得到普通通知。
            runCatching {
                builder.addExtras(
                    Bundle().apply {
                        putBoolean("android.requestPromotedOngoing", true)
                    },
                )
            }
        }
        // API 37 才有公开方法；保留反射兼容，旧系统没有该方法时忽略。
        runCatching {
            val method = Notification.Builder::class.java.getMethod(
                "setRequestPromotedOngoing",
                Boolean::class.javaPrimitiveType,
            )
            method.invoke(builder, true)
        }
    }
}
