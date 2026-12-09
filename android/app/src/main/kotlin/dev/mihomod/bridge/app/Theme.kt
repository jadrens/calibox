package dev.mihomod.bridge.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import dev.mihomod.bridge.R
import java.util.*

/**
 * Light/dark mode and accent colour. The mode overrides the night bit of the activity's
 * configuration, so the night resources and themes apply as usual. The calibox palette is
 * built in. Wallpaper and preset accents can override its tonal roles.
 */
internal object Theme {
    const val MODE_SYSTEM: String = "system"
    const val MODE_LIGHT: String = "light"
    const val MODE_DARK: String = "dark"
    val MODES: Array<String?> = arrayOf<String?>(MODE_SYSTEM, MODE_LIGHT, MODE_DARK)

    const val ACCENT_SYSTEM: String = "system"
    const val ACCENT_CALIBOX: String = "calibox"

    /** Accent names with their seed colours.  */
    val ACCENTS: Array<String?> = arrayOf<String?>("blue", "teal", "green", "amber", "orange", "red", "pink", "purple")
    val SEEDS: IntArray = intArrayOf(
        -0xc5a439, -0xff7685, -0xd182ce, -0x4f7700, -0x1f99e6,
        -0x39d7d8, -0x3de7a5, -0x95c04b
    )

    // Resource ids in Palette role order.
    private val ROLES = intArrayOf(
        R.color.app_primary, R.color.app_on_primary,
        R.color.app_primary_container, R.color.app_on_primary_container,
        R.color.app_background, R.color.app_surface, R.color.app_surface_variant,
        R.color.app_on_surface, R.color.app_on_surface_variant, R.color.app_outline
    )
    private val WALLPAPER_ROLES = intArrayOf(
        R.color.wallpaper_primary, R.color.wallpaper_on_primary,
        R.color.wallpaper_primary_container, R.color.wallpaper_on_primary_container,
        R.color.wallpaper_background, R.color.wallpaper_surface, R.color.wallpaper_surface_variant,
        R.color.wallpaper_on_surface, R.color.wallpaper_on_surface_variant, R.color.wallpaper_outline
    )

    private var cachedKey: String? = null
    private var cached: IntArray? = null

    fun mode(context: Context): String {
        val mode: String = Prefs.get(context).getString(Prefs.THEME_MODE, MODE_SYSTEM)!!
        return if (Arrays.asList<String?>(*MODES).contains(mode)) mode else MODE_SYSTEM
    }

    fun accent(context: Context): String? {
        val accent = Prefs.get(context).getString(Prefs.THEME_ACCENT, ACCENT_CALIBOX)
        if (ACCENT_SYSTEM == accent && dynamic()) return accent
        return if (seed(accent) != 0) accent else ACCENT_CALIBOX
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
        val night = if (mode == MODE_DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        if ((config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night) return base
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        return base.createConfigurationContext(config)
    }

    fun night(context: Context): Boolean {
        return ((context.getResources().getConfiguration().uiMode and Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES)
    }

    /** The colour of an app_* resource under the chosen accent.  */
    fun color(context: Context, res: Int): Int {
        val accent = accent(context)
        if (ACCENT_CALIBOX != accent) {
            for (role in ROLES.indices) {
                if (ROLES[role] != res) continue
                return if (ACCENT_SYSTEM == accent)
                    context.getColor(WALLPAPER_ROLES[role])
                else
                    dev.mihomod.bridge.app.Theme.palette(
                        dev.mihomod.bridge.app.Theme.seed(accent),
                        dev.mihomod.bridge.app.Theme.night(context)
                    )!![role]
            }
        }
        return context.getColor(res)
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
