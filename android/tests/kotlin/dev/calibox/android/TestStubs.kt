package dev.calibox.android

/**
 * Minimal Lang and R resource ID stubs so pure JVM classes (Controller, Brands, Root)
 * compile and run cleanly in standalone kotlinc host regression tests.
 */
object Lang {
    @JvmStatic
    fun text(id: Int, vararg args: Any?): String =
        if (args.isEmpty()) "res#$id" else "res#$id(${args.joinToString(",")})"
}

object R {
    object string {
        const val err_not_json = 1001
        const val err_response_large = 1002
        const val err_secret_newline = 1003
        const val err_connect = 1004
        const val err_http_response = 1005
        const val err_http_status = 1006
        const val err_http_chunk = 1007
        const val err_http_header = 1008
        const val err_http_closed = 1009
        const val err_no_su = 1010
        const val err_root_timeout = 1011
        const val err_root_interrupted = 1012
    }

    object drawable {
        const val ic_brand_openai = 2001
        const val ic_brand_anthropic = 2002
        const val ic_brand_claude = 2003
        const val ic_brand_gemini = 2004
        const val ic_brand_google = 2005
        const val ic_brand_meta = 2006
        const val ic_brand_microsoft = 2007
        const val ic_brand_apple = 2008
        const val ic_brand_grok = 2009
        const val ic_brand_deepseek = 2010
        const val ic_brand_perplexity = 2011
        const val ic_brand_mistral = 2012
        const val ic_brand_ai = 2013
        const val ic_brand_github = 2014
        const val ic_brand_telegram = 2015
        const val ic_brand_whatsapp = 2016
        const val ic_brand_x = 2017
        const val ic_brand_reddit = 2018
        const val ic_brand_discord = 2019
        const val ic_brand_tiktok = 2020
        const val ic_brand_pixiv = 2021
        const val ic_brand_youtube = 2022
        const val ic_brand_netflix = 2023
        const val ic_brand_twitch = 2024
        const val ic_brand_bahamut = 2025
        const val ic_brand_stream = 2026
        const val ic_brand_social = 2027
        const val ic_brand_bitcoin = 2028
        const val ic_brand_ads = 2029
        const val ic_brand_censor = 2030
        const val ic_brand_download = 2031
        const val ic_brand_fallback = 2032
        const val ic_brand_load = 2033
        const val ic_brand_global = 2034
        const val ic_brand_flag_cn = 2035
        const val ic_brand_flag_tw = 2036
        const val ic_brand_flag_jp = 2037
        const val ic_brand_flag_us = 2038
    }
}
