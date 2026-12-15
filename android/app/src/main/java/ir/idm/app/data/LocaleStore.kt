package ir.idm.app.data

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * The app's own language choice.
 *
 * An empty tag means "follow the system", which is right for most people. Applied in
 * `MainActivity.attachBaseContext`, so it works on every supported API level (8+) without
 * pulling in appcompat just for `setApplicationLocales`.
 */
object LocaleStore {

    private const val PREFS = "idm_ui"
    private const val KEY = "language"

    const val SYSTEM = ""
    const val PERSIAN = "fa"
    const val ENGLISH = "en"

    fun tag(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, SYSTEM).orEmpty()

    fun setTag(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, tag)
            .apply()
    }

    /** Wrap the base context so every resource lookup uses the chosen language. */
    fun wrap(base: Context): Context {
        val tag = tag(base)
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
