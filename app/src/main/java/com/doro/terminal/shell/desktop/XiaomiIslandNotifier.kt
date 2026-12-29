package com.doro.terminal.shell.desktop

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import org.json.JSONObject

/**
 * 小米 HyperOS 焦点通知 / 超级岛（miui.focus.param v2）。
 *
 * 仅在 HyperOS 3+ 暴露 focus protocol 时附加模板；是否渲染由 HyperOS SystemUI
 * 自己决定，权限未开放或系统不识别时自然退化为普通前台通知。
 */
internal object XiaomiIslandNotifier {
    private const val PROTOCOL_SETTING = "notification_focus_protocol"
    private const val MIN_ISLAND_PROTOCOL = 3
    private const val PARAM_KEY = "miui.focus.param"
    private const val PICS_KEY = "miui.focus.pics"
    private const val PIC_KEY = "miui.focus.pic_linuxhub"
    private const val BUSINESS = "linuxhub_desktop"

    /**
     * 小米/Redmi/POCO 设备检测。优先看品牌，再用 MIUI/HyperOS 系统属性兜底，
     * 不依赖需要额外权限的私有 API。
     */
    private val deviceIsXiaomi: Boolean by lazy { detectXiaomiDevice() }

    fun isXiaomiDevice(): Boolean = deviceIsXiaomi

    private fun detectXiaomiDevice(): Boolean {
        val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        if (maker.contains("xiaomi") || maker.contains("redmi") ||
            maker.contains("poco") || maker.contains("blackshark")
        ) {
            return true
        }
        return runCatching {
            val systemProperties = Class.forName("android.os.SystemProperties")
            val get = systemProperties.getMethod(
                "get",
                String::class.java,
                String::class.java,
            )
            (get.invoke(null, "ro.mi.os.version.name", "") as? String).orEmpty().isNotBlank() ||
                (get.invoke(null, "ro.miui.ui.version.name", "") as? String).orEmpty().isNotBlank()
        }.getOrDefault(false)
    }

    /** HyperOS 3+ 才把 miui.focus.param 画成超级岛。 */
    fun isHyperOsIslandSupported(context: Context): Boolean {
        if (!isXiaomiDevice()) return false
        val protocol = runCatching {
            Settings.System.getInt(context.contentResolver, PROTOCOL_SETTING, 0)
        }.getOrDefault(0)
        return protocol >= MIN_ISLAND_PROTOCOL
    }

    fun apply(
        context: Context,
        builder: Notification.Builder,
        title: String,
        content: String,
    ): Boolean {
        if (!isHyperOsIslandSupported(context)) return false
        return runCatching {
            // 首页同款透明无边框标志；不要用带底板的启动器图标。
            val icon = Icon.createWithResource(context, R.mipmap.ic_launcher_linuxhub_foreground)
            builder.addExtras(
                Bundle().apply {
                    putString(PARAM_KEY, buildParamJson(title, content))
                    putBundle(
                        PICS_KEY,
                        Bundle().apply { putParcelable(PIC_KEY, icon) },
                    )
                },
            )
            true
        }.getOrDefault(false)
    }

    private fun buildParamJson(title: String, content: String): String {
        val picInfo = JSONObject()
            .put("type", 1)
            .put("pic", PIC_KEY)
        val imageTextInfoLeft = JSONObject()
            .put("type", 1)
            .put("picInfo", picInfo)
            .put(
                "textInfo",
                JSONObject()
                    .put("frontTitle", "LinuxHub")
                    .put("title", tr(R.string.apps_island_running_short))
                    .put("content", tr(R.string.apps_island_ubuntu_desktop))
                    .put("useHighLight", false),
            )
        val paramIsland = JSONObject()
            .put("islandProperty", 1)
            .put("islandOrder", true)
            .put("islandTimeout", 28_800)
            .put(
                "bigIslandArea",
                JSONObject()
                    .put("imageTextInfoLeft", imageTextInfoLeft)
                    .put("textInfo", JSONObject().put("title", tr(R.string.apps_island_running_short))),
            )
            .put("smallIslandArea", JSONObject().put("picInfo", picInfo))
        val paramV2 = JSONObject()
            .put("protocol", 1)
            .put("business", BUSINESS)
            .put("enableFloat", false)
            .put("updatable", true)
            .put("isShowNotification", true)
            .put("reopen", "reopen")
            .put("sequence", System.currentTimeMillis())
            .put("ticker", tr(R.string.apps_island_running_ticker))
            .put("tickerPic", PIC_KEY)
            .put("aodTitle", tr(R.string.apps_island_running_ticker))
            .put("aodPic", PIC_KEY)
            .put("islandFirstFloat", false)
            .put("param_island", paramIsland)
            .put(
                "baseInfo",
                JSONObject()
                    .put("type", 2)
                    .put("title", title)
                    .put("content", content),
            )
        return JSONObject().put("param_v2", paramV2).toString()
    }
}
