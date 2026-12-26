package dev.calibox.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import kotlin.concurrent.Volatile

/**
 * App language. Android 13+ keeps the per-app locale itself (also editable in the system
 * settings); older versions store the choice here and every context is wrapped with it.
 */
object Lang {
    /** Language tags offered in the app; "" follows the system.  */
    val TAGS: Array<String?> = arrayOf<String?>("", "en", "zh")

    private const val PREFS = "app"
    private const val KEY = "language"

    // Always the application context, so nothing short-lived is held.
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var strings: Context? = null

    /** Code without a context of its own (root, controller, deployer) reads text from here.  */
    fun init(application: Context) {
        strings = wrap(application)
    }

    fun text(id: Int): String {
        return strings!!.getString(id)
    }

    fun text(id: Int, vararg args: Any?): String {
        return strings!!.getString(id, *args)
    }

    /** The chosen tag, "" when following the system.  */
    fun current(context: Context): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService<LocaleManager?>(LocaleManager::class.java)!!
                .getApplicationLocales()
            return if (locales.isEmpty()) "" else locales.get(0).getLanguage()
        }
        return prefs(context)!!.getString(KEY, "")
    }

    /** Applies a tag from [.TAGS]; the activity is recreated in the new language.  */
    fun set(activity: Activity, tag: String) {
        if (tag == current(activity)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The system recreates the activities itself.
            activity.getSystemService<LocaleManager?>(LocaleManager::class.java)!!.setApplicationLocales(
                if (tag.isEmpty())
                    LocaleList.getEmptyLocaleList()
                else
                    LocaleList.forLanguageTags(tag)
            )
            return
        }
        prefs(activity)!!.edit().putString(KEY, tag).apply()
        strings = wrap(activity.getApplicationContext())
        activity.recreate()
    }

    /** For attachBaseContext: applies the stored language before Android 13.  */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val tag: String = prefs(base)!!.getString(KEY, "")!!
        if (tag.isEmpty()) return base
        val config = Configuration(base.getResources().getConfiguration())
        config.setLocales(LocaleList.forLanguageTags(tag))
        return base.createConfigurationContext(config)
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
