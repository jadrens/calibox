package dev.calibox.android.app

import dev.calibox.android.R
import java.util.*

/** Brand and symbol icons for proxy group names and GeoSite rule payloads.  */
internal object Brands {
    // Group name keywords to brand logos, first match wins. "=" means a whole word of the name.
    private val BRANDS = arrayOf<Array<Any?>?>(
        arrayOf<Any?>("openai", R.drawable.ic_brand_openai),
        arrayOf<Any?>("chatgpt", R.drawable.ic_brand_openai),
        arrayOf<Any?>("=gpt", R.drawable.ic_brand_openai),
        arrayOf<Any?>("anthropic", R.drawable.ic_brand_anthropic),
        arrayOf<Any?>("claude", R.drawable.ic_brand_claude),
        arrayOf<Any?>("gemini", R.drawable.ic_brand_gemini),
        arrayOf<Any?>("bard", R.drawable.ic_brand_gemini),
        arrayOf<Any?>("google", R.drawable.ic_brand_google),
        arrayOf<Any?>("谷歌", R.drawable.ic_brand_google),
        arrayOf<Any?>("=meta", R.drawable.ic_brand_meta),
        arrayOf<Any?>("llama", R.drawable.ic_brand_meta),
        arrayOf<Any?>("microsoft", R.drawable.ic_brand_microsoft),
        arrayOf<Any?>("微软", R.drawable.ic_brand_microsoft),
        arrayOf<Any?>("copilot", R.drawable.ic_brand_microsoft),
        arrayOf<Any?>("=bing", R.drawable.ic_brand_microsoft),
        arrayOf<Any?>("azure", R.drawable.ic_brand_microsoft),
        arrayOf<Any?>("apple", R.drawable.ic_brand_apple),
        arrayOf<Any?>("苹果", R.drawable.ic_brand_apple),
        arrayOf<Any?>("grok", R.drawable.ic_brand_grok),
        arrayOf<Any?>("=xai", R.drawable.ic_brand_grok),
        arrayOf<Any?>("deepseek", R.drawable.ic_brand_deepseek),
        arrayOf<Any?>("perplexity", R.drawable.ic_brand_perplexity),
        arrayOf<Any?>("mistral", R.drawable.ic_brand_mistral),
        arrayOf<Any?>("=ai", R.drawable.ic_brand_ai),
        arrayOf<Any?>("otherai", R.drawable.ic_brand_ai),
        arrayOf<Any?>("=genai", R.drawable.ic_brand_ai),
        arrayOf<Any?>("=aigc", R.drawable.ic_brand_ai),
        arrayOf<Any?>("=llm", R.drawable.ic_brand_ai),
        arrayOf<Any?>("人工智能", R.drawable.ic_brand_ai),
        arrayOf<Any?>("github", R.drawable.ic_brand_github),
        arrayOf<Any?>("telegram", R.drawable.ic_brand_telegram),
        arrayOf<Any?>("whatsapp", R.drawable.ic_brand_whatsapp),
        arrayOf<Any?>("=x", R.drawable.ic_brand_x),
        arrayOf<Any?>("twitter", R.drawable.ic_brand_x),
        arrayOf<Any?>("reddit", R.drawable.ic_brand_reddit),
        arrayOf<Any?>("discord", R.drawable.ic_brand_discord),
        arrayOf<Any?>("tiktok", R.drawable.ic_brand_tiktok),
        arrayOf<Any?>("pixiv", R.drawable.ic_brand_pixiv),
        arrayOf<Any?>("youtube", R.drawable.ic_brand_youtube),
        arrayOf<Any?>("netflix", R.drawable.ic_brand_netflix),
        arrayOf<Any?>("twitch", R.drawable.ic_brand_twitch),
        arrayOf<Any?>("bahamut", R.drawable.ic_brand_bahamut),
        arrayOf<Any?>("stream", R.drawable.ic_brand_stream),
        arrayOf<Any?>("social", R.drawable.ic_brand_social),
        arrayOf<Any?>("crypto", R.drawable.ic_brand_bitcoin),
        arrayOf<Any?>("=ads", R.drawable.ic_brand_ads),
        arrayOf<Any?>("censer", R.drawable.ic_brand_censor),
        arrayOf<Any?>("=gfw", R.drawable.ic_brand_censor),
        arrayOf<Any?>("download", R.drawable.ic_brand_download),
        arrayOf<Any?>("=cdn", R.drawable.ic_brand_download),
        arrayOf<Any?>("fallback", R.drawable.ic_brand_fallback),
        arrayOf<Any?>("=load", R.drawable.ic_brand_load),
        arrayOf<Any?>("=global", R.drawable.ic_brand_global),
        arrayOf<Any?>("=china", R.drawable.ic_brand_flag_cn),
        arrayOf<Any?>("=cn", R.drawable.ic_brand_flag_cn),
        arrayOf<Any?>("=tw", R.drawable.ic_brand_flag_tw),
        arrayOf<Any?>("=jp", R.drawable.ic_brand_flag_jp),
        arrayOf<Any?>("=us", R.drawable.ic_brand_flag_us),
    )

    /** Logo for a group name, 0 if none matches.  */
    fun icon(name: String): Int {
        val lower = name.lowercase()
        val words =
            Arrays.asList<String?>(*lower.split("[^a-z0-9]+".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray())
        for (brand in BRANDS) {
            val key = brand!![0] as String
            val match = if (key.startsWith("=")) words.contains(key.substring(1)) else lower.contains(key)
            if (match) return brand[1] as Int
        }
        return 0
    }

    /**
     * Logo for the site set a GeoSite rule matched, e.g. google, category-ads-all, openai@cn.
     * Negations such as geolocation-!cn are dropped so they don't pick up the flag they exclude.
     */
    fun geosite(payload: String): Int {
        return icon(payload.replace("!\\w+".toRegex(), "").replace("@.*$".toRegex(), ""))
    }
}
