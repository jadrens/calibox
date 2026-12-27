package dev.calibox.android.app

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import dev.calibox.android.R
import kotlin.concurrent.Volatile

/**
 * Light, dark or black mode and accent colour. The mode overrides the night bit of the activity's
 * configuration, so the night resources and themes apply as usual; black is dark with its
 * surfaces pressed to black. The calibox palette is built in. Wallpaper and preset accents can
 * override its tonal roles.
 */
internal object Theme {
    const val MODE_SYSTEM: String = "system"
    const val MODE_LIGHT: String = "light"
    const val MODE_DARK: String = "dark"
    const val MODE_BLACK: String = "black"
    val MODES: Array<String?> = arrayOf<String?>(MODE_SYSTEM, MODE_LIGHT, MODE_DARK, MODE_BLACK)

    const val ACCENT_SYSTEM: String = "system"
    const val ACCENT_CALIBOX: String = "calibox"

    /** Accent names with their seed colours.  */
    val ACCENTS: Array<String?> = arrayOf<String?>("blue", "teal", "green", "amber", "orange", "red", "pink", "purple")
    val SEEDS: IntArray = intArrayOf(
        -0xc5a439, -0xff7685, -0xd182ce, -0x4f7700, -0x1f99e6,
        -0x39d7d8, -0x3de7a5, -0x95c04b
    )

    private val ACCENT_ROLES = mapOf(
        R.color.app_primary to Palette.PRIMARY,
        R.color.app_on_primary to Palette.ON_PRIMARY,
        R.color.app_primary_container to Palette.PRIMARY_CONTAINER,
        R.color.app_on_primary_container to Palette.ON_PRIMARY_CONTAINER,
        R.color.app_secondary_container to Palette.PRIMARY_CONTAINER,
        R.color.app_on_secondary_container to Palette.ON_PRIMARY_CONTAINER,
        R.color.app_background to Palette.BACKGROUND,
        R.color.app_surface to Palette.SURFACE,
        R.color.app_surface_variant to Palette.SURFACE_VARIANT,
        R.color.app_nested to Palette.SURFACE,
        R.color.app_nested_outline to Palette.OUTLINE,
        R.color.app_badge to Palette.SURFACE_VARIANT,
        R.color.app_nav to Palette.SURFACE,
        R.color.app_on_surface to Palette.ON_SURFACE,
        R.color.app_on_surface_variant to Palette.ON_SURFACE_VARIANT,
        R.color.app_outline to Palette.OUTLINE
    )
    private val WALLPAPER_ROLES = mapOf(
        R.color.app_primary to R.color.wallpaper_primary,
        R.color.app_on_primary to R.color.wallpaper_on_primary,
        R.color.app_primary_container to R.color.wallpaper_primary_container,
        R.color.app_on_primary_container to R.color.wallpaper_on_primary_container,
        R.color.app_secondary_container to R.color.wallpaper_secondary_container,
        R.color.app_on_secondary_container to R.color.wallpaper_on_secondary_container,
        R.color.app_background to R.color.wallpaper_background,
        R.color.app_surface to R.color.wallpaper_surface,
        R.color.app_surface_variant to R.color.wallpaper_surface_variant,
        R.color.app_nested to R.color.wallpaper_surface,
        R.color.app_nested_outline to R.color.wallpaper_outline,
        R.color.app_badge to R.color.wallpaper_surface_variant,
        R.color.app_nav to R.color.wallpaper_surface,
        R.color.app_on_surface to R.color.wallpaper_on_surface,
        R.color.app_on_surface_variant to R.color.wallpaper_on_surface_variant,
        R.color.app_outline to R.color.wallpaper_outline
    )

    /** Surfaces of the black mode.  */
    private val BLACK = mapOf(
        R.color.app_background to 0x000000,
        R.color.app_surface to 0x121212,
        R.color.app_surface_variant to 0x1F1F1F,
        R.color.app_nested to 0x1C1C1C,
        R.color.app_nested_outline to 0x3A3A3A,
        R.color.app_badge to 0x2C2C2C,
        R.color.app_nav to 0x141414,
        R.color.app_outline to 0x333333
    )

    private var cachedKey: String? = null
    private var cached: IntArray? = null

    @Volatile
    private var observedPrefs: SharedPreferences? = null

    @Volatile
    private var cachedMode: String = MODE_SYSTEM

    @Volatile
    private var cachedAccent: String = ACCENT_CALIBOX

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key == Prefs.THEME_MODE || key == Prefs.THEME_ACCENT) {
            cachedMode = normalizeMode(prefs.getString(Prefs.THEME_MODE, MODE_SYSTEM))
            cachedAccent = normalizeAccent(prefs.getString(Prefs.THEME_ACCENT, ACCENT_CALIBOX))
        }
    }

    private fun normalizeMode(raw: String?): String = when (raw) {
        MODE_SYSTEM, MODE_LIGHT, MODE_DARK, MODE_BLACK -> raw
        else -> MODE_SYSTEM
    }

    private fun normalizeAccent(raw: String?): String {
        if (ACCENT_SYSTEM == raw && dynamic()) return ACCENT_SYSTEM
        return if (raw != null && seed(raw) != 0) raw else ACCENT_CALIBOX
    }

    private fun ensurePrefs(context: Context) {
        val prefs = Prefs.get(context)
        if (observedPrefs === prefs) return
        synchronized(this) {
            if (observedPrefs === prefs) return
            observedPrefs?.unregisterOnSharedPreferenceChangeListener(prefListener)
            cachedMode = normalizeMode(prefs.getString(Prefs.THEME_MODE, MODE_SYSTEM))
            cachedAccent = normalizeAccent(prefs.getString(Prefs.THEME_ACCENT, ACCENT_CALIBOX))
            prefs.registerOnSharedPreferenceChangeListener(prefListener)
            observedPrefs = prefs
        }
    }

    fun mode(context: Context): String {
        ensurePrefs(context)
        return cachedMode
    }

    fun accent(context: Context): String? {
        ensurePrefs(context)
        return cachedAccent
    }

    fun seed(accent: String?): Int {
        for (i in ACCENTS.indices) if (ACCENTS[i] == accent) return SEEDS[i]
        return 0
    }

    /** Whether the system palette follows the wallpaper.  */
    fun dynamic(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }

    /** For attachBaseContext: forces the night bit when the mode is not "system".  */
    fun wrap(base: Context): Context {
        val mode = mode(base)
        if (mode == MODE_SYSTEM) return base
        val config = Configuration(base.getResources().getConfiguration())
        val night = if (mode == MODE_LIGHT) Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
        if ((config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night) return base
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }

    fun night(context: Context): Boolean {
        return ((context.getResources().getConfiguration().uiMode and Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES)
    }

    /** The colour of an app_* resource under the chosen mode and accent.  */
    fun color(context: Context, res: Int): Int {
        if (mode(context) == MODE_BLACK) BLACK[res]?.let { return it or (0xFF shl 24) }
        val accent = accent(context)
        if (accent == ACCENT_SYSTEM) return context.getColor(WALLPAPER_ROLES[res] ?: res)
        if (accent == ACCENT_CALIBOX) return context.getColor(res)
        val role = ACCENT_ROLES[res] ?: return context.getColor(res)
        return palette(seed(accent), night(context))!![role]
    }

    /** Background of the selected node: the container in light mode, a 14% primary tint in dark.  */
    fun nodeActive(context: Context): Int {
        if (!night(context)) return color(context, R.color.app_primary_container)
        return Palette.blend(color(context, R.color.app_primary), color(context, R.color.app_nested), 0.14f)
    }

    @Synchronized
    private fun palette(seed: Int, dark: Boolean): IntArray? {
        val key = Integer.toHexString(seed) + dark
        if (key != cachedKey) {
            cached = Palette.of(seed, dark)
            cachedKey = key
        }
        return cached
    }
}
