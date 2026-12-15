package ir.idm.app.data

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Choices that only affect how the app looks: language and theme.
 *
 * They live in SharedPreferences rather than DataStore because both are read *before*
 * the first frame - in `attachBaseContext` and in the theme call - where a suspend
 * read would be in the way.
 */
object UiPrefs {

    private const val PREFS = "idm_ui"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_THEME = "theme"

    const val SYSTEM = ""
    const val PERSIAN = "fa"
    const val ENGLISH = "en"

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    fun language(context: Context): String =
        prefs(context).getString(KEY_LANGUAGE, SYSTEM).orEmpty()

    fun setLanguage(context: Context, tag: String) {
        prefs(context).edit().putString(KEY_LANGUAGE, tag).apply()
    }

    fun theme(context: Context): String =
        prefs(context).getString(KEY_THEME, THEME_SYSTEM).orEmpty()

    fun setTheme(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_THEME, mode).apply()
    }

    /** Wrap the base context so every resource lookup uses the chosen language. */
    fun wrap(base: Context): Context {
        val tag = language(base)
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
