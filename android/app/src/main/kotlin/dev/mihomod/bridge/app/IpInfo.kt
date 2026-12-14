package dev.mihomod.bridge.app

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Exit IP probe: STUN for UDP exit IP + ip-api.com (blog fields=66846719) for org/type/quality. */
internal object IpInfo {
    private const val IP_API_FIELDS = "66846719"

    enum class Type { RESIDENTIAL, BUSINESS, MOBILE, UNKNOWN }
    enum class Quality { GOOD, FAIR, RISK, UNKNOWN }

    class Result(
        val ip: String,
        val countryCode: String?,
        val org: String?,
        val type: Type,
        val quality: Quality,
        val source: String,
        val stunMillis: Long?,
    )

    fun probe(context: Context, server: Stun.Server): Result? {
        val stun = try { Stun.probe(server) } catch (_: RuntimeException) { null }
        val mapped = stun?.mapped
        val stunIp = mapped?.address?.hostAddress
        val geo = try { queryIpApi(stunIp) } catch (_: IOException) { null } catch (_: RuntimeException) { null }

        if (geo != null) {
            val ip = stunIp ?: geo.optString("query").trim()
            if (ip.isEmpty()) return null
            val country = geo.optString("countryCode").trim().takeIf { it.length == 2 }?.uppercase()
                ?: offlineCountry(context, mapped?.address)
            val org = geo.optString("org").trim()
                .ifEmpty { geo.optString("asname").trim() }
                .ifEmpty { geo.optString("isp").trim() }
                .takeIf { it.isNotEmpty() }
            val mobile = geo.optBoolean("mobile", false)
            val proxy = geo.optBoolean("proxy", false)
            val hosting = geo.optBoolean("hosting", false)
            val type = when {
                mobile -> Type.MOBILE
                hosting -> Type.BUSINESS
                else -> Type.RESIDENTIAL
            }
            val quality = when {
                proxy -> Quality.RISK
                hosting -> Quality.FAIR
                else -> Quality.GOOD
            }
            return Result(ip, country, org, type, quality, if (stunIp != null) server.name else "HTTP", if (stunIp != null) stun.millis else null)
        }
        if (stunIp != null) {
            return Result(stunIp, offlineCountry(context, mapped.address), null, Type.UNKNOWN, Quality.UNKNOWN, server.name, stun.millis)
        }
        return null
    }

    private fun queryIpApi(ip: String?): JSONObject? {
        val path = if (ip.isNullOrBlank()) {
            "http://ip-api.com/json/?fields=$IP_API_FIELDS"
        } else {
            "http://ip-api.com/json/${URLEncoder.encode(ip, "UTF-8")}?fields=$IP_API_FIELDS"
        }
        val conn = (URL(path).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 7000
            setRequestProperty("User-Agent", "calibox")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            val json = JSONObject(body)
            return if (json.optString("status") == "fail") null else json
        } finally {
            conn.disconnect()
        }
    }

    private fun offlineCountry(context: Context, address: InetAddress?): String? {
        if (address == null) return null
        return try { GeoIp.countries(context, listOf(address))[address] } catch (_: RuntimeException) { null }
    }
}
