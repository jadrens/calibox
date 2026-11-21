package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;

import dev.mihomod.bridge.R;

/**
 * Light/dark mode and accent colour. The mode overrides the night bit of the activity's
 * configuration, so the night resources and themes apply as usual. The calibox palette is
 * built in. Wallpaper and preset accents can override its tonal roles.
 */
final class Theme {
    static final String MODE_SYSTEM = "system";
    static final String MODE_LIGHT = "light";
    static final String MODE_DARK = "dark";
    static final String[] MODES = {MODE_SYSTEM, MODE_LIGHT, MODE_DARK};

    static final String ACCENT_SYSTEM = "system";
    static final String ACCENT_CALIBOX = "calibox";
    /** Accent names with their seed colours. */
    static final String[] ACCENTS = {"blue", "teal", "green", "amber", "orange", "red", "pink", "purple"};
    static final int[] SEEDS = {0xFF3A5BC7, 0xFF00897B, 0xFF2E7D32, 0xFFB08900, 0xFFE0661A,
            0xFFC62828, 0xFFC2185B, 0xFF6A3FB5};

    // Resource ids in Palette role order.
    private static final int[] ROLES = {R.color.app_primary, R.color.app_on_primary,
            R.color.app_primary_container, R.color.app_on_primary_container,
            R.color.app_background, R.color.app_surface, R.color.app_surface_variant,
            R.color.app_on_surface, R.color.app_on_surface_variant, R.color.app_outline};
    private static final int[] WALLPAPER_ROLES = {R.color.wallpaper_primary, R.color.wallpaper_on_primary,
            R.color.wallpaper_primary_container, R.color.wallpaper_on_primary_container,
            R.color.wallpaper_background, R.color.wallpaper_surface, R.color.wallpaper_surface_variant,
            R.color.wallpaper_on_surface, R.color.wallpaper_on_surface_variant, R.color.wallpaper_outline};

    private static String cachedKey;
    private static int[] cached;

    private Theme() {}

    static String mode(Context context) {
        String mode = Prefs.get(context).getString(Prefs.THEME_MODE, MODE_SYSTEM);
        return java.util.Arrays.asList(MODES).contains(mode) ? mode : MODE_SYSTEM;
    }

    static String accent(Context context) {
        String accent = Prefs.get(context).getString(Prefs.THEME_ACCENT, ACCENT_CALIBOX);
        if (ACCENT_SYSTEM.equals(accent) && dynamic()) return accent;
        return seed(accent) != 0 ? accent : ACCENT_CALIBOX;
    }

    static int seed(String accent) {
        for (int i = 0; i < ACCENTS.length; i++) if (ACCENTS[i].equals(accent)) return SEEDS[i];
        return 0;
    }

    /** Whether the system palette follows the wallpaper. */
    static boolean dynamic() { return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S; }

    /** For attachBaseContext: forces the night bit when the mode is not "system". */
    static Context wrap(Context base) {
        String mode = mode(base);
        if (mode.equals(MODE_SYSTEM)) return base;
        Configuration config = new Configuration(base.getResources().getConfiguration());
        int night = mode.equals(MODE_DARK) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        if ((config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == night) return base;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
        return base.createConfigurationContext(config);
    }

    static boolean night(Context context) {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** The colour of an app_* resource under the chosen accent. */
    static int color(Context context, int res) {
        String accent = accent(context);
        if (!ACCENT_CALIBOX.equals(accent)) {
            for (int role = 0; role < ROLES.length; role++) {
                if (ROLES[role] != res) continue;
                return ACCENT_SYSTEM.equals(accent) ? context.getColor(WALLPAPER_ROLES[role])
                        : palette(seed(accent), night(context))[role];
            }
        }
        return context.getColor(res);
    }

    private static synchronized int[] palette(int seed, boolean dark) {
        String key = Integer.toHexString(seed) + dark;
        if (!key.equals(cachedKey)) {
            cached = Palette.of(seed, dark);
            cachedKey = key;
        }
        return cached;
    }
}
