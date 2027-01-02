package com.java.myapplication

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 整套界面风格。
 *
 * LiquidGlass 是原有默认外观；Material3 是第二套独立渲染的 Google M3 外观。
 * 两套共用页面状态、业务动作和数据模型，只切换 UI 材质与组件。
 */
enum class AppUiStyle(
    val storageValue: String,
    val label: String,
) {
    LiquidGlass("liquid_glass", "液态玻璃"),
    Material3("material3", "Material 3");

    companion object {
        fun fromValue(value: String?): AppUiStyle =
            entries.firstOrNull { it.storageValue == value } ?: LiquidGlass
    }
}

enum class AppThemeMode(
    val storageValue: String,
    val label: String,
) {
    System("system", "跟随系统"),
    Light("light", "浅色"),
    Dark("dark", "深色");

    companion object {
        fun fromValue(value: String?): AppThemeMode =
            entries.firstOrNull { it.storageValue == value } ?: System
    }
}

/** M3 的主题色来源；Dynamic = Android 12+ 系统取色，老系统回退到紫色基线。 */
enum class AppThemeColor(
    val storageValue: String,
    val label: String,
    val seedArgb: Long,
) {
    Dynamic("dynamic", "动态", 0xFF6750A4),
    Purple("purple", "紫", 0xFF6750A4),
    Blue("blue", "蓝", 0xFF0B57D0),
    Green("green", "绿", 0xFF2E7D32),
    Teal("teal", "青", 0xFF006A6A),
    Orange("orange", "橙", 0xFFB26A00),
    Pink("pink", "粉", 0xFFA83E6B);

    companion object {
        fun fromValue(value: String?): AppThemeColor =
            entries.firstOrNull { it.storageValue == value } ?: Dynamic
    }
}

/** 全局界面风格与 M3 主题设置。切换后只触发 Compose 重组，不重建 Activity。 */
internal object AppUiPreferences {
    private const val PREFS = "app_ui_style"
    private const val KEY_STYLE = "ui_style"
    private const val KEY_THEME_MODE = "m3_theme_mode"
    private const val KEY_THEME_COLOR = "m3_theme_color"

    var uiStyle by mutableStateOf(AppUiStyle.LiquidGlass)
        private set

    var themeMode by mutableStateOf(AppThemeMode.System)
        private set

    var themeColor by mutableStateOf(AppThemeColor.Dynamic)
        private set

    fun load(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        uiStyle = AppUiStyle.fromValue(prefs.getString(KEY_STYLE, null))
        themeMode = AppThemeMode.fromValue(prefs.getString(KEY_THEME_MODE, null))
        themeColor = AppThemeColor.fromValue(prefs.getString(KEY_THEME_COLOR, null))
    }

    fun setUiStyle(context: Context, style: AppUiStyle) {
        if (uiStyle == style) return
        if (style == AppUiStyle.LiquidGlass) AppPalette.clearMaterial3()
        uiStyle = style
        prefs(context).edit().putString(KEY_STYLE, style.storageValue).apply()
    }

    fun setThemeMode(context: Context, mode: AppThemeMode) {
        if (themeMode == mode) return
        themeMode = mode
        prefs(context).edit().putString(KEY_THEME_MODE, mode.storageValue).apply()
    }

    fun setThemeColor(context: Context, color: AppThemeColor) {
        if (themeColor == color) return
        themeColor = color
        prefs(context).edit().putString(KEY_THEME_COLOR, color.storageValue).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

internal val LocalAppUiStyle = staticCompositionLocalOf { AppUiStyle.LiquidGlass }

internal val isMaterial3Ui: Boolean
    @Composable get() = LocalAppUiStyle.current == AppUiStyle.Material3
