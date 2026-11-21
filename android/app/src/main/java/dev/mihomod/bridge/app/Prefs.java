package dev.mihomod.bridge.app;

import android.content.Context;
import android.content.SharedPreferences;

/** App-side preferences; everything about the core itself lives in mihomo. */
final class Prefs {
    static final String API_MANUAL = "api_manual";
    static final String API_HOST = "api_host";
    static final String API_PORT = "api_port";
    static final String API_SECRET = "api_secret";
    static final String TEST_URL = "latency_test_url";
    static final String TEST_TIMEOUT = "latency_test_timeout";
    static final String AUTO_CLOSE = "auto_close_old_connections";
    static final String PROXY_SORT = "proxy_sort";
    static final String HIDE_DEAD = "hide_unavailable_proxies";
    static final String ALLOW_DIRECT_LANDING = "allow_connect_landing_directly";
    static final String FOLD_GROUPS = "fold_groups_by_suffix";
    static final String FOLD_RELAYS = "fold_relay_variants";
    static final String PROXY_LAYOUT = "proxy_layout";
    static final String EXPANDED = "expanded_groups";
    static final String SUBSCRIPTION = "subscription_url";
    static final String SUBSCRIPTION_UPDATED = "subscription_updated_at";
    static final String SUBSCRIPTION_HEADERS = "subscription_headers";
    static final String SUBSCRIPTION_PROXY_MODE = "subscription_proxy_mode";
    static final String SUBSCRIPTION_PROXY = "subscription_proxy";
    static final String LOG_LEVEL = "log_level";
    static final String CONNECTION_SORT = "connection_sort";
    static final String SETTINGS_CATEGORY = "settings_category";
    static final String DASHBOARD_TAB = "dashboard_tab";
    static final String SECTION_OPEN = "section_open_";
    static final String THEME_MODE = "theme_mode";
    static final String THEME_ACCENT = "theme_accent";

    static final String DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204";

    private Prefs() {}

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences("app", Context.MODE_PRIVATE);
    }
}
