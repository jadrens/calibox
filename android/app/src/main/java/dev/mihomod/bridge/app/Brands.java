package dev.mihomod.bridge.app;

import dev.mihomod.bridge.R;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Brand and symbol icons for proxy group names and GeoSite rule payloads. */
final class Brands {
    private Brands() {}

    // Group name keywords to brand logos, first match wins. "=" means a whole word of the name.
    private static final Object[][] BRANDS = {
            {"openai", R.drawable.ic_brand_openai},
            {"chatgpt", R.drawable.ic_brand_openai},
            {"=gpt", R.drawable.ic_brand_openai},
            {"anthropic", R.drawable.ic_brand_anthropic},
            {"claude", R.drawable.ic_brand_claude},
            {"gemini", R.drawable.ic_brand_gemini},
            {"bard", R.drawable.ic_brand_gemini},
            {"google", R.drawable.ic_brand_google},
            {"谷歌", R.drawable.ic_brand_google},
            {"=meta", R.drawable.ic_brand_meta},
            {"llama", R.drawable.ic_brand_meta},
            {"microsoft", R.drawable.ic_brand_microsoft},
            {"微软", R.drawable.ic_brand_microsoft},
            {"copilot", R.drawable.ic_brand_microsoft},
            {"=bing", R.drawable.ic_brand_microsoft},
            {"azure", R.drawable.ic_brand_microsoft},
            {"apple", R.drawable.ic_brand_apple},
            {"苹果", R.drawable.ic_brand_apple},
            {"grok", R.drawable.ic_brand_grok},
            {"=xai", R.drawable.ic_brand_grok},
            {"deepseek", R.drawable.ic_brand_deepseek},
            {"perplexity", R.drawable.ic_brand_perplexity},
            {"mistral", R.drawable.ic_brand_mistral},
            {"=ai", R.drawable.ic_brand_ai},
            {"otherai", R.drawable.ic_brand_ai},
            {"=genai", R.drawable.ic_brand_ai},
            {"=aigc", R.drawable.ic_brand_ai},
            {"=llm", R.drawable.ic_brand_ai},
            {"人工智能", R.drawable.ic_brand_ai},
            {"github", R.drawable.ic_brand_github},
            {"telegram", R.drawable.ic_brand_telegram},
            {"whatsapp", R.drawable.ic_brand_whatsapp},
            {"=x", R.drawable.ic_brand_x},
            {"twitter", R.drawable.ic_brand_x},
            {"reddit", R.drawable.ic_brand_reddit},
            {"discord", R.drawable.ic_brand_discord},
            {"tiktok", R.drawable.ic_brand_tiktok},
            {"pixiv", R.drawable.ic_brand_pixiv},
            {"youtube", R.drawable.ic_brand_youtube},
            {"netflix", R.drawable.ic_brand_netflix},
            {"twitch", R.drawable.ic_brand_twitch},
            {"bahamut", R.drawable.ic_brand_bahamut},
            {"stream", R.drawable.ic_brand_stream},
            {"social", R.drawable.ic_brand_social},
            {"crypto", R.drawable.ic_brand_bitcoin},
            {"=ads", R.drawable.ic_brand_ads},
            {"censer", R.drawable.ic_brand_censor},
            {"=gfw", R.drawable.ic_brand_censor},
            {"download", R.drawable.ic_brand_download},
            {"=cdn", R.drawable.ic_brand_download},
            {"fallback", R.drawable.ic_brand_fallback},
            {"=load", R.drawable.ic_brand_load},
            {"=global", R.drawable.ic_brand_global},
            {"=china", R.drawable.ic_brand_flag_cn},
            {"=cn", R.drawable.ic_brand_flag_cn},
            {"=tw", R.drawable.ic_brand_flag_tw},
            {"=jp", R.drawable.ic_brand_flag_jp},
            {"=us", R.drawable.ic_brand_flag_us},
    };

    /** Logo for a group name, 0 if none matches. */
    static int icon(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        List<String> words = Arrays.asList(lower.split("[^a-z0-9]+"));
        for (Object[] brand : BRANDS) {
            String key = (String) brand[0];
            boolean match = key.startsWith("=") ? words.contains(key.substring(1)) : lower.contains(key);
            if (match) return (int) brand[1];
        }
        return 0;
    }

    /**
     * Logo for the site set a GeoSite rule matched, e.g. google, category-ads-all, openai@cn.
     * Negations such as geolocation-!cn are dropped so they don't pick up the flag they exclude.
     */
    static int geosite(String payload) {
        return icon(payload.replaceAll("!\\w+", "").replaceAll("@.*$", ""));
    }
}
