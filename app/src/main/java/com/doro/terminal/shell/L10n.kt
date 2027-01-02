package com.doro.terminal.shell

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.app.Activity
import android.preference.PreferenceManager
import androidx.annotation.StringRes
import java.util.Locale

/**
 * Minimal in-app localization for the app and the guest desktop.
 *
 * The selected language is stored in the default SharedPreferences so the
 * settings UI can use the existing preference widgets. Activities wrap their
 * base context with [wrap]; code outside Compose reads resources through [tr].
 */
object L10n {
    const val SYSTEM = "system"
    const val KEY = "appLanguage"

    private data class Cached(val language: String, val resources: Resources)

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var cache: Cached? = null
    @Volatile
    private var testProvider: ((Int, Array<out Any>) -> String)? = null

    /** Test-only hook: lets plain JVM unit tests resolve resource ids. */
    @androidx.annotation.VisibleForTesting
    fun setTestProvider(provider: ((Int, Array<out Any>) -> String)?) {
        testProvider = provider
    }

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
        cache = null
    }

    /** Raw preference: "system", "en", "ru" or "zh-CN". */
    @Suppress("DEPRECATION")
    fun languageTag(context: Context): String {
        val raw = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY, SYSTEM) ?: SYSTEM
        return if (raw == SYSTEM) SYSTEM else normalize(raw)
    }

    /** Effective language after resolving "system" against the Android locale. */
    fun resolveLanguage(context: Context): String {
        val tag = languageTag(context)
        if (tag != SYSTEM) return tag
        val systemLanguage = Resources.getSystem().configuration.locales[0]?.language.orEmpty()
        return when {
            systemLanguage.startsWith("zh", ignoreCase = true) -> "zh-CN"
            systemLanguage.equals("ru", ignoreCase = true) -> "ru"
            else -> "en"
        }
    }

    fun setLanguage(context: Context, tag: String) {
        val stored = if (tag == SYSTEM) SYSTEM else normalize(tag)
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(KEY, stored)
            .apply()
        cache = null
    }

    fun wrap(base: Context): Context {
        val language = resolveLanguage(base)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        cache = null
        return base.createConfigurationContext(configuration)
    }

    fun tr(@StringRes id: Int, vararg args: Any): String {
        testProvider?.let { return it(id, args) }
        val context = appContext ?: return ""
        val language = resolveLanguage(context)
        val resources = cache?.takeIf { it.language == language }?.resources ?: run {
            val configuration = Configuration(context.resources.configuration)
            configuration.setLocale(Locale.forLanguageTag(language))
            context.createConfigurationContext(configuration).resources.also {
                cache = Cached(language, it)
            }
        }
        return if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
    }

    fun normalize(tag: String): String = when {
        tag.startsWith("zh", ignoreCase = true) -> "zh-CN"
        tag.startsWith("ru", ignoreCase = true) -> "ru"
        else -> "en"
    }
}

/** Global string lookup usable from Compose and plain Kotlin code. */
fun tr(@StringRes id: Int, vararg args: Any): String = L10n.tr(id, *args)

/** Finds the hosting Activity through Compose/ContextThemeWrapper layers. */
fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
