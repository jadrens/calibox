package dev.calibox.android.app

import android.content.Context
import android.content.SharedPreferences

/** App-side preferences; everything about the core itself lives in calibox-core.  */
internal object Prefs {
    const val API_MANUAL: String = "api_manual"
    const val API_HOST: String = "api_host"
    const val API_PORT: String = "api_port"
    const val API_SECRET: String = "api_secret"
    const val API_ALLOW_LAN: String = "api_allow_lan"
    const val TEST_URL: String = "latency_test_url"
    const val TEST_TIMEOUT: String = "latency_test_timeout"
    const val UNIFIED_DELAY: String = "unified_delay"
    const val AUTO_CLOSE: String = "auto_close_old_connections"
    const val PROXY_SORT: String = "proxy_sort"
    const val HIDE_DEAD: String = "hide_unavailable_proxies"
    const val ALLOW_DIRECT_LANDING: String = "allow_connect_landing_directly"
    const val FOLD_GROUPS: String = "fold_groups_by_suffix"
    const val FOLD_RELAYS: String = "fold_relay_variants"
    const val PROXY_LAYOUT: String = "proxy_layout"
    const val EXPANDED: String = "expanded_groups"
    const val SUBSCRIPTION: String = "subscription_url"
    const val SUBSCRIPTION_UPDATED: String = "subscription_updated_at"
    const val SUBSCRIPTION_HEADERS: String = "subscription_headers"
    const val SUBSCRIPTION_PROXY_MODE: String = "subscription_proxy_mode"
    const val SUBSCRIPTION_PROXY: String = "subscription_proxy"
    const val LOG_LEVEL: String = "log_level"
    const val CONNECTION_SORT: String = "connection_sort"
    const val STATS_DIMENSION: String = "stats_dimension"
    const val STATS_SORT: String = "stats_sort"
    const val SETTINGS_CATEGORY: String = "settings_category"
    const val DASHBOARD_TAB: String = "dashboard_tab"
    const val ONBOARDED: String = "onboarded"
    const val BATTERY_ASKED: String = "battery-asked"
    const val SECTION_OPEN: String = "section_open_"
    const val THEME_MODE: String = "theme_mode"
    const val THEME_ACCENT: String = "theme_accent"
    const val STUN_SERVER: String = "stun_server"
    const val HOME_IP_CARD: String = "home_ip_card"
    const val AUTO_BG_PROBE: String = "auto_background_probe"
    const val BG_PROBE_INTERVAL_MINS: String = "background_probe_interval_mins"
    const val NETWORK_SWITCH_RULES: String = "network_switch_rules"
    const val BACKUP_SKIP_INVALID: String = "backup_skip_invalid"

    const val DEFAULT_TEST_URL: String = "https://www.gstatic.com/generate_204"

    fun get(context: Context): SharedPreferences {
        return context.getSharedPreferences("app", Context.MODE_PRIVATE)
    }
}
