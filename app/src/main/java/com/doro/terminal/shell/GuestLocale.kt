package com.doro.terminal.shell

import android.content.Context

/** Supported Ubuntu guest locales. */
enum class GuestLocale(
    val languageTag: String,
    val unixLocale: String,
    val languageEnv: String,
    val xdgLocale: String,
    val nativeName: String,
) {
    EN(
        languageTag = "en",
        unixLocale = "en_US.UTF-8",
        languageEnv = "en_US:en",
        xdgLocale = "en_US",
        nativeName = "English",
    ),
    RU(
        languageTag = "ru",
        unixLocale = "ru_RU.UTF-8",
        languageEnv = "ru_RU:ru:en",
        xdgLocale = "ru_RU",
        nativeName = "Русский",
    ),
    ZH(
        languageTag = "zh-CN",
        unixLocale = "zh_CN.UTF-8",
        languageEnv = "zh_CN:zh:en",
        xdgLocale = "zh_CN",
        nativeName = "中文",
    );

    val envExports: String
        get() = "export LANG=$unixLocale LC_ALL=$unixLocale LANGUAGE=$languageEnv"

    /** Directory name used by glibc under /usr/lib/locale. */
    val localeDirectory: String
        get() = unixLocale.replace("UTF-8", "utf8")

    companion object {
        fun forLanguage(languageTag: String?): GuestLocale = when {
            languageTag?.startsWith("ru", ignoreCase = true) == true -> RU
            languageTag?.startsWith("zh", ignoreCase = true) == true -> ZH
            else -> EN
        }

        fun current(context: Context): GuestLocale = forLanguage(L10n.resolveLanguage(context))
    }
}
