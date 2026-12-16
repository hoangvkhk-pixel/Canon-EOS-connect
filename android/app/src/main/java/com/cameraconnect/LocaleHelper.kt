package com.cameraconnect

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import java.util.Locale

/** In-app language choice (independent of the system language). "" = follow the system. */
object LocaleHelper {
    val LANGS = listOf("vi" to "Tiếng Việt", "en" to "English", "ru" to "Русский", "fr" to "Français",
        "de" to "Deutsch", "ja" to "日本語", "es" to "Español")

    private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)
    fun current(c: Context): String = prefs(c).getString("lang", "") ?: ""
    fun set(c: Context, code: String) { prefs(c).edit().putString("lang", code).apply() }

    fun wrap(base: Context): Context {
        val code = current(base)
        if (code.isEmpty()) return base
        val conf = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(code)) }
        return base.createConfigurationContext(conf)
    }
}

/** String lookup in the chosen language, usable from non-UI code (ViewModel, service). */
fun Context.t(@StringRes id: Int, vararg args: Any): String = LocaleHelper.wrap(this).getString(id, *args)
