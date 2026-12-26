package dev.calibox.android.app

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Exit IP probe: STUN for UDP exit IP + ipwho.is over HTTPS for country/org metadata. */
internal object IpInfo {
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
        val geo = try { queryGeoIp(stunIp) } catch (_: IOException) { null } catch (_: RuntimeException) { null }

        if (geo != null) {
            val ip = stunIp ?: geo.optString("ip").trim()
            if (ip.isEmpty()) return null
            val country = geo.optString("country_code").trim().takeIf { it.length == 2 }?.uppercase()
                ?: offlineCountry(context, mapped?.address)
            val connection = geo.optJSONObject("connection")
            val org = connection?.optString("org")?.trim().orEmpty()
                .ifEmpty { connection?.optString("isp")?.trim().orEmpty() }
                .ifEmpty { connection?.optString("domain")?.trim().orEmpty() }
                .takeIf { it.isNotEmpty() }
            val security = geo.optJSONObject("security")
            val proxy = security != null && (
                security.optBoolean("proxy", false)
                    || security.optBoolean("vpn", false)
                    || security.optBoolean("tor", false)
            )
            val hosting = security?.optBoolean("hosting", false) ?: false
            val type = when {
                hosting -> Type.BUSINESS
                security != null -> Type.RESIDENTIAL
                else -> Type.UNKNOWN
            }
            val quality = when {
                proxy -> Quality.RISK
                hosting -> Quality.FAIR
                security != null -> Quality.GOOD
                else -> Quality.UNKNOWN
            }
            return Result(ip, country, org, type, quality, if (stunIp != null) server.name else "HTTPS", if (stunIp != null) stun.millis else null)
        }
        if (stunIp != null) {
            return Result(stunIp, offlineCountry(context, mapped.address), null, Type.UNKNOWN, Quality.UNKNOWN, server.name, stun.millis)
        }
        return null
    }

    private fun queryGeoIp(ip: String?): JSONObject? {
        val path = if (ip.isNullOrBlank()) {
            "https://ipwho.is/"
        } else {
            "https://ipwho.is/${URLEncoder.encode(ip, "UTF-8")}"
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
            return if (json.optBoolean("success", true)) json else null
        } finally {
            conn.disconnect()
        }
    }

    private fun offlineCountry(context: Context, address: InetAddress?): String? {
        if (address == null) return null
        return try { GeoIp.countries(context, listOf(address))[address] } catch (_: RuntimeException) { null }
    }
}
