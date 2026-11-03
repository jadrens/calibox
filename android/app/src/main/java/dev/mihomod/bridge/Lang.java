package dev.mihomod.bridge;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.LocaleManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.LocaleList;

/**
 * App language. Android 13+ keeps the per-app locale itself (also editable in the system
 * settings); older versions store the choice here and every context is wrapped with it.
 */
public final class Lang {
    /** Language tags offered in the app; "" follows the system. */
    public static final String[] TAGS = {"", "en", "zh"};

    private static final String PREFS = "app";
    private static final String KEY = "language";
    // Always the application context, so nothing short-lived is held.
    @SuppressLint("StaticFieldLeak")
    private static volatile Context strings;

    private Lang() {}

    /** Code without a context of its own (root, controller, deployer) reads text from here. */
    static void init(Context application) { strings = wrap(application); }

    public static String text(int id) { return strings.getString(id); }

    public static String text(int id, Object... args) { return strings.getString(id, args); }

    /** The chosen tag, "" when following the system. */
    public static String current(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            LocaleList locales = context.getSystemService(LocaleManager.class)
                    .getApplicationLocales();
            return locales.isEmpty() ? "" : locales.get(0).getLanguage();
        }
        return prefs(context).getString(KEY, "");
    }

    /** Applies a tag from {@link #TAGS}; the activity is recreated in the new language. */
    public static void set(Activity activity, String tag) {
        if (tag.equals(current(activity))) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The system recreates the activities itself.
            activity.getSystemService(LocaleManager.class).setApplicationLocales(tag.isEmpty()
                    ? LocaleList.getEmptyLocaleList() : LocaleList.forLanguageTags(tag));
            return;
        }
        prefs(activity).edit().putString(KEY, tag).apply();
        strings = wrap(activity.getApplicationContext());
        activity.recreate();
    }

    /** For attachBaseContext: applies the stored language before Android 13. */
    public static Context wrap(Context base) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base;
        String tag = prefs(base).getString(KEY, "");
        if (tag.isEmpty()) return base;
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocales(LocaleList.forLanguageTags(tag));
        return base.createConfigurationContext(config);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
