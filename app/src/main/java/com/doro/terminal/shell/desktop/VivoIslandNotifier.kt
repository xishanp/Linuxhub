package com.doro.terminal.shell.desktop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.java.myapplication.IslandSettings
import com.java.myapplication.MainActivity

/**
 * vivo OriginOS SuperX / 原子岛协议。
 *
 * 只在 vivo / iQOO 设备上走私有 extras；其他设备不调用、不崩溃，仍由
 * DesktopForegroundNotification 的普通公共通知承担降级展示。
 */
internal object VivoIslandNotifier {
    private const val TAG = "VIVO_SUPERX_TAG"
    private const val NOTIFICATION_ID = 4102
    private const val CHANNEL_ID = "linuxhub_desktop_island"
    private const val SCENE = "TIMER"

    private const val OPERATION = "notification.superx.operation"
    private const val TEMPLATE = "notification.superx.template"
    private const val SHOW_NOTIFY = "notification.superx.showNotify"
    private const val ISLAND_NOTIFY = "notification.superx.islandNotify"
    private const val SCENE_KEY = "notification.superx.scene"
    private const val CHANGED_RECORD = "notification.superx.changedRecord"
    private const val CLICK_RESP = "notification.superx.clickResp"
    private const val BASE_INFOS = "notification.superx.baseInfos"
    private const val INFOS = "notification.superx.infos"
    private const val SHORT_INFOS = "notification.superx.shortInfos"
    private const val ISLAND = "notification.superx.island"
    private const val CAPSULE = "notification.superx.capsule"

    private const val BASE_ICON = "notification.superx.baseInfos.icon"
    private const val BASE_TITLE = "notification.superx.baseInfos.title"
    private const val BASE_CONTENT = "notification.superx.baseInfos.content"
    private const val BASE_SUB_INFO = "notification.superx.baseInfos.subInfo"
    private const val BASE_SUB_TEXT = "notification.superx.baseInfos.subText"

    private const val INFO_DESCRIBE = "notification.superx.infos.describe"
    private const val INFO_CORE_INFO = "notification.superx.infos.coreInfo"
    private const val INFO_IMAGE = "notification.superx.infos.image"
    private const val INFO_IMAGE_CLICK_RESP = "notification.superx.infos.imageClickResp"

    private const val SHORT_IMAGE = "notification.superx.shortInfos.image"
    private const val SHORT_CORE_INFO = "notification.superx.shortInfos.coreInfoShort"
    private const val SHORT_DESCRIBE = "notification.superx.shortInfos.describeShort"
    private const val SHORT_IMAGE_CLICK_RESP = "notification.superx.shortInfos.imageClickResp"

    private const val ISLAND_LEFT_TEMPLATE = "island.superx.leftTemplate"
    private const val ISLAND_RIGHT_TEMPLATE = "island.superx.rightTemplate"
    private const val ISLAND_SHOW_BAR = "island.superx.showBarWhenCard"
    private const val ISLAND_CLICK = "island.superx.islandClick"
    private const val ISLAND_CLICK_RESP = "island.superx.clickResp"
    private const val ISLAND_LEFT_INFO = "island.superx.leftInfo"
    private const val ISLAND_LEFT_ICON = "island.superx.leftInfo.icon"
    private const val ISLAND_LEFT_CONTENT = "island.superx.leftInfo.content"
    private const val ISLAND_RIGHT_INFO = "island.superx.rightInfo"
    private const val ISLAND_RIGHT_CAPSULE = "island.superx.rightInfo.capsuleContent"
    private const val ISLAND_RIGHT_CLICK_RESP = "island.superx.rightInfo.clickResp"

    private const val CAPSULE_STATE = "notification.superx.capsule.state"
    private const val CAPSULE_ICON = "notification.superx.capsule.icon"
    private const val CAPSULE_CONTENT = "notification.superx.capsule.content"
    private const val CAPSULE_CLICK_RESP = "notification.superx.capsule.clickResp"

    private val scenes = listOf(
        "NAVIGATION", "MOVIE", "HEALTH_REGISTER", "TAXI", "TAKEOUT", "DELIEVERY",
        "CAR_STATE", "METTING", "TRAIN", "FLIGHT", "INCALLING", "VOIPCALL",
        "TIMER", "RIDE_GUIDE", "CRITICAL",
    )

    fun isVivoDevice(context: Context): Boolean {
        val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        if (maker.contains("vivo") || maker.contains("iqoo")) return true
        return runCatching {
            context.packageManager.getPackageInfo("com.vivo.systemuiplugin", 0)
            true
        }.getOrDefault(false)
    }

    fun sync(context: Context, running: Boolean) {
        if (!isVivoDevice(context)) return
        if (!IslandSettings.enabled(context) || !running) {
            end(context)
            return
        }
        // Android 16+ 已公开 Live Updates 时走 PublicIslandNotifier，避免和私有协议
        // 同时上岛产生两条通知。
        if (Build.VERSION.SDK_INT >= 36 && PublicIslandNotifier.canPostPromoted(context)) return
        runCatching {
            grantScenes(context)
            ensureChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            val startedAt = LinuxHubDesktopSession.startedAtMillis()
                .takeIf { it > 0L } ?: System.currentTimeMillis()
            val title = tr(R.string.apps_island_title_running)
            val content = tr(R.string.apps_island_content_running)
            val click = desktopPendingIntent(context)
            val icon = Icon.createWithResource(context, R.mipmap.ic_launcher_linuxhub_foreground)
            val extras = Bundle().apply {
                putInt(OPERATION, 0)
                putInt(TEMPLATE, 4)
                putBoolean(SHOW_NOTIFY, false)
                putBoolean(ISLAND_NOTIFY, true)
                putString(SCENE_KEY, SCENE)
                putInt(CHANGED_RECORD, (System.currentTimeMillis() / 1000L).toInt())
                putParcelable(CLICK_RESP, click)
                putBundle(BASE_INFOS, Bundle().apply {
                    putParcelable(BASE_ICON, icon)
                    putCharSequence(BASE_TITLE, title)
                    putCharSequence(BASE_CONTENT, content)
                    putInt(BASE_SUB_INFO, 1)
                    putString(BASE_SUB_TEXT, content)
                })
                putBundle(INFOS, Bundle().apply {
                    putString(INFO_DESCRIBE, title)
                    putString(INFO_CORE_INFO, content)
                    putParcelable(INFO_IMAGE, icon)
                    putParcelable(INFO_IMAGE_CLICK_RESP, click)
                })
                putBundle(SHORT_INFOS, Bundle().apply {
                    putParcelable(SHORT_IMAGE, icon)
                    putString(SHORT_CORE_INFO, content)
                    putString(SHORT_DESCRIBE, title)
                    putParcelable(SHORT_IMAGE_CLICK_RESP, click)
                })
                putBundle(ISLAND, Bundle().apply {
                    putInt(ISLAND_LEFT_TEMPLATE, 1)
                    putInt(ISLAND_RIGHT_TEMPLATE, 6)
                    putBoolean(ISLAND_SHOW_BAR, false)
                    putInt(ISLAND_CLICK, 0)
                    putParcelable(ISLAND_CLICK_RESP, click)
                    putBundle(ISLAND_LEFT_INFO, Bundle().apply {
                        putParcelable(ISLAND_LEFT_ICON, icon)
                        putString(ISLAND_LEFT_CONTENT, title)
                    })
                    putBundle(ISLAND_RIGHT_INFO, Bundle().apply {
                        putCharSequence(ISLAND_RIGHT_CAPSULE, tr(R.string.apps_island_running_short))
                        putParcelable(ISLAND_RIGHT_CLICK_RESP, click)
                    })
                })
                putBundle(CAPSULE, Bundle().apply {
                    putInt(CAPSULE_STATE, 1)
                    putParcelable(CAPSULE_ICON, icon)
                    putString(CAPSULE_CONTENT, tr(R.string.apps_island_running_short))
                    putParcelable(CAPSULE_CLICK_RESP, click)
                })
            }
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_linuxhub_blank)
                .setLargeIcon(icon)
                .setContentTitle(title)
                .setContentText(content)
                .setContentIntent(click)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setWhen(startedAt)
                .setUsesChronometer(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setExtras(extras)
                .build()
            manager.notify(TAG, NOTIFICATION_ID, notification)
        }
    }

    fun end(context: Context) {
        if (!isVivoDevice(context)) return
        runCatching {
            grantScenes(context)
            ensureChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            val end = Bundle().apply {
                putInt(OPERATION, 2)
                putBoolean(SHOW_NOTIFY, false)
                putString(SCENE_KEY, SCENE)
                putInt(CHANGED_RECORD, Int.MAX_VALUE)
            }
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_linuxhub_blank)
                .setContentTitle("")
                .setContentText("")
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setTimeoutAfter(1000L)
                .setExtras(end)
                .build()
            manager.notify(TAG, NOTIFICATION_ID, notification)
        }
    }

    private fun grantScenes(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val method = NotificationManager::class.java.getMethod(
            "setSuperXInfosSceneList",
            List::class.java,
            List::class.java,
            List::class.java,
            List::class.java,
        )
        val enabled = ArrayList<String>()
        val packages = ArrayList<String>()
        val allowed = ArrayList<String>()
        repeat(scenes.size) {
            enabled.add("true")
            packages.add(context.packageName)
            allowed.add("true")
        }
        method.invoke(manager, ArrayList(scenes), enabled, packages, allowed)
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                tr(R.string.notification_island_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                tr(R.string.notification_island_channel_description)
                setShowBadge(false)
            },
        )
    }

    private fun desktopPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(DesktopForegroundNotification.EXTRA_OPEN_DESKTOP, true)
        }
        return PendingIntent.getActivity(
            context,
            4102,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
