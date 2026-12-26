package com.doro.terminal.shell.desktop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.doro.terminal.shell.R
import com.java.myapplication.IslandSettings
import com.java.myapplication.MainActivity

/** Shared foreground notification for the two processes that carry a desktop session. */
object DesktopForegroundNotification {
    const val CHANNEL_ID = "linuxhub_desktop_session"
    const val ISLAND_CHANNEL_ID = "linuxhub_desktop_island_public"
    const val NOTIFICATION_ID = 4101
    const val EXTRA_OPEN_DESKTOP = "com.java.myapplication.OPEN_DESKTOP"

    fun startForeground(service: Service) {
        ensureChannel(service)
        service.startForeground(NOTIFICATION_ID, build(service))
        VivoIslandNotifier.sync(service, running = true)
    }

    fun refresh(context: Context) {
        if (!LinuxHubDesktopSession.status(context).running) {
            VivoIslandNotifier.end(context)
            return
        }
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, build(context))
        VivoIslandNotifier.sync(context, running = true)
    }

    fun dismiss(service: Service) {
        val manager = service.getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID)
        VivoIslandNotifier.end(service)
    }

    private fun build(context: Context): Notification {
        val islandEnabled = IslandSettings.enabled(context)
        val openApp = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (islandEnabled) putExtra(EXTRA_OPEN_DESKTOP, true)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val forceStop = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val forceStopIntent = PendingIntent.getActivity(
            context,
            1,
            forceStop,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val startedAt = LinuxHubDesktopSession.startedAtMillis()
            .takeIf { it > 0L } ?: System.currentTimeMillis()
        val channelId = if (islandEnabled && !VivoIslandNotifier.isVivoDevice(context)) {
            ISLAND_CHANNEL_ID
        } else {
            CHANNEL_ID
        }
        val title = context.getString(R.string.desktop_session_notification_title)
        val text = context.getString(R.string.desktop_session_notification_text)
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_island_capsule)
            .addExtras(
                Bundle().apply {
                    // 展开态只保留小图标，不再显示左侧大图；小图标用透明安全边版本。
                    putBoolean("android.app.preferSmallIcon", true)
                },
            )
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .addAction(
                R.drawable.ic_stat_linuxhub,
                context.getString(R.string.desktop_session_notification_force_stop),
                forceStopIntent,
            )
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (islandEnabled) {
            builder
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setWhen(startedAt)
                .setUsesChronometer(true)
                .setShowWhen(true)
            PublicIslandNotifier.apply(context, builder)
            XiaomiIslandNotifier.apply(context, builder, title, text)
        } else {
            builder.setShowWhen(false)
        }
        return builder.build()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.desktop_session_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.desktop_session_notification_text)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ISLAND_CHANNEL_ID,
                "LinuxHub 上岛",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Ubuntu 桌面运行状态"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }
}
