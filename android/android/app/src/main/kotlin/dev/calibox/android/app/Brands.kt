package dev.calibox.android.app

import dev.calibox.android.R
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Brand and symbol icons for proxy group names and GeoSite rule payloads.  */
internal object Brands {
    private class Rule(val keyword: String, val wholeWord: Boolean, val iconRes: Int)

    // Group name keywords to brand logos, first match wins. "=" means a whole word of the name.
    private val RULES = arrayOf(
        Rule("openai", false, R.drawable.ic_brand_openai),
        Rule("chatgpt", false, R.drawable.ic_brand_openai),
        Rule("gpt", true, R.drawable.ic_brand_openai),
        Rule("anthropic", false, R.drawable.ic_brand_anthropic),
        Rule("claude", false, R.drawable.ic_brand_claude),
        Rule("gemini", false, R.drawable.ic_brand_gemini),
        Rule("bard", false, R.drawable.ic_brand_gemini),
        Rule("google", false, R.drawable.ic_brand_google),
        Rule("谷歌", false, R.drawable.ic_brand_google),
        Rule("meta", true, R.drawable.ic_brand_meta),
        Rule("llama", false, R.drawable.ic_brand_meta),
        Rule("microsoft", false, R.drawable.ic_brand_microsoft),
        Rule("微软", false, R.drawable.ic_brand_microsoft),
        Rule("copilot", false, R.drawable.ic_brand_microsoft),
        Rule("bing", true, R.drawable.ic_brand_microsoft),
        Rule("azure", false, R.drawable.ic_brand_microsoft),
        Rule("apple", false, R.drawable.ic_brand_apple),
        Rule("苹果", false, R.drawable.ic_brand_apple),
        Rule("grok", false, R.drawable.ic_brand_grok),
        Rule("xai", true, R.drawable.ic_brand_grok),
        Rule("deepseek", false, R.drawable.ic_brand_deepseek),
        Rule("perplexity", false, R.drawable.ic_brand_perplexity),
        Rule("mistral", false, R.drawable.ic_brand_mistral),
        Rule("ai", true, R.drawable.ic_brand_ai),
        Rule("otherai", false, R.drawable.ic_brand_ai),
        Rule("genai", true, R.drawable.ic_brand_ai),
        Rule("aigc", true, R.drawable.ic_brand_ai),
        Rule("llm", true, R.drawable.ic_brand_ai),
        Rule("人工智能", false, R.drawable.ic_brand_ai),
        Rule("github", false, R.drawable.ic_brand_github),
        Rule("telegram", false, R.drawable.ic_brand_telegram),
        Rule("whatsapp", false, R.drawable.ic_brand_whatsapp),
        Rule("x", true, R.drawable.ic_brand_x),
        Rule("twitter", false, R.drawable.ic_brand_x),
        Rule("reddit", false, R.drawable.ic_brand_reddit),
        Rule("discord", false, R.drawable.ic_brand_discord),
        Rule("tiktok", false, R.drawable.ic_brand_tiktok),
        Rule("pixiv", false, R.drawable.ic_brand_pixiv),
        Rule("youtube", false, R.drawable.ic_brand_youtube),
        Rule("netflix", false, R.drawable.ic_brand_netflix),
        Rule("twitch", false, R.drawable.ic_brand_twitch),
        Rule("bahamut", false, R.drawable.ic_brand_bahamut),
        Rule("stream", false, R.drawable.ic_brand_stream),
        Rule("social", false, R.drawable.ic_brand_social),
        Rule("crypto", false, R.drawable.ic_brand_bitcoin),
        Rule("ads", true, R.drawable.ic_brand_ads),
        Rule("censer", false, R.drawable.ic_brand_censor),
        Rule("gfw", true, R.drawable.ic_brand_censor),
        Rule("download", false, R.drawable.ic_brand_download),
        Rule("cdn", true, R.drawable.ic_brand_download),
        Rule("fallback", false, R.drawable.ic_brand_fallback),
        Rule("load", true, R.drawable.ic_brand_load),
        Rule("global", true, R.drawable.ic_brand_global),
        Rule("china", true, R.drawable.ic_brand_flag_cn),
        Rule("cn", true, R.drawable.ic_brand_flag_cn),
        Rule("tw", true, R.drawable.ic_brand_flag_tw),
        Rule("jp", true, R.drawable.ic_brand_flag_jp),
        Rule("us", true, R.drawable.ic_brand_flag_us),
    )

    private val NEGATION_RE = Regex("!\\w+")
    private const val CACHE_CAP = 1024
    private val iconCache = ConcurrentHashMap<String, Int>()
    private val geositeCache = ConcurrentHashMap<String, Int>()

    private fun isAsciiWordChar(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in '0'..'9')

    private fun hasWholeWord(lower: String, word: String): Boolean {
        var idx = lower.indexOf(word)
        while (idx >= 0) {
            val leftOk = idx == 0 || !isAsciiWordChar(lower[idx - 1])
            val end = idx + word.length
            val rightOk = end == lower.length || !isAsciiWordChar(lower[end])
            if (leftOk && rightOk) return true
            idx = lower.indexOf(word, idx + 1)
        }
        return false
    }

    /** Logo for a group name, 0 if none matches.  */
    fun icon(name: String): Int {
        if (name.isEmpty()) return 0
        iconCache[name]?.let { return it }
        val lower = name.lowercase(Locale.ROOT)
        var resolved = 0
        for (rule in RULES) {
            val match = if (rule.wholeWord) {
                hasWholeWord(lower, rule.keyword)
            } else {
                lower.contains(rule.keyword)
            }
            if (match) {
                resolved = rule.iconRes
                break
            }
        }
        if (iconCache.size >= CACHE_CAP) iconCache.clear()
        iconCache[name] = resolved
        return resolved
    }

    /**
     * Logo for the site set a GeoSite rule matched, e.g. google, category-ads-all, openai@cn.
     * Negations such as geolocation-!cn are dropped so they don't pick up the flag they exclude.
     */
    fun geosite(payload: String): Int {
        if (payload.isEmpty()) return 0
        geositeCache[payload]?.let { return it }
        val at = payload.indexOf('@')
        val withoutAttr = if (at >= 0) payload.substring(0, at) else payload
        val cleaned = if (withoutAttr.indexOf('!') >= 0) NEGATION_RE.replace(withoutAttr, "") else withoutAttr
        val resolved = icon(cleaned)
        if (geositeCache.size >= CACHE_CAP) geositeCache.clear()
        geositeCache[payload] = resolved
        return resolved
    }
}
