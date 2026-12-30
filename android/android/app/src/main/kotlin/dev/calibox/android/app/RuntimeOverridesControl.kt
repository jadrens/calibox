package dev.calibox.android.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * Coordinator for `calibox-core` runtime configuration persistence (`config.db`) and saved overrides:
 * - Syncs `"persist-runtime-config"` across `profile-options.json`, prepared runtime config, and hot `PATCH /configs`
 * - Queries and deletes individual or all overrides via `/configs/overrides[/{key}]` when live
 * - Falls back to direct SQLite inspection/cleanup of `work-dir/config.db` when offline (never creating `config.db` on read)
 */
internal object RuntimeOverridesControl {

    data class OverrideItem(
        val key: String,
        val category: String,
        val valueText: String,
        val baseValueText: String?,
        val active: Boolean,
        val updatedAtSec: Long
    )

    data class Snapshot(
        val persistEnabled: Boolean,
        val yamlDefault: Boolean?,
        val count: Int,
        val items: List<OverrideItem>,
        val live: Boolean
    )

    enum class ApplyOutcome {
        LIVE,
        SAVED_FOR_NEXT_START,
        LIVE_WITH_RUNTIME_WARN,
        PATCH_REJECTED
    }

    data class ApplyResult(
        val enabled: Boolean,
        val outcome: ApplyOutcome,
        val detail: String? = null
    )

    private val DNS_PATCH_FIELDS = linkedMapOf(
        "enable" to "dns.enable",
        "ipv6" to "dns.ipv6",
        "mode" to "dns.mode",
        "prefer" to "dns.prefer",
        "dns_hijack" to "dns.dns-hijack",
        "ns" to "dns.ns",
        "base_ns" to "dns.base-ns",
        "proxy_ns" to "dns.proxy-ns",
        "update_ns" to "dns.update-ns",
        "cache_algorithm" to "dns.cache.algorithm",
        "fake_ip_v4" to "dns.fake-ip.ipv4-range",
        "fake_ip_v6" to "dns.fake-ip.ipv6-range",
        "fake_ip_mode" to "dns.fake-ip.mode"
    )

    private val TUN_PATCH_FIELDS = linkedMapOf(
        "stack" to "tun.stack",
        "mtu" to "tun.mtu",
        "auto_route" to "tun.auto-route",
        "auto_redirect" to "tun.linux.auto-redirect",
        "strict_route" to "tun.strict-route",
        "endpoint_independent_nat" to "tun.endpoint-independent-nat",
        "forward_icmp" to "tun.forward-icmp"
    )

    private val DIRECT_DB_TO_KEY = linkedMapOf(
        "mode" to ("mode" to "general"),
        "log-level" to ("log-level" to "general"),
        "find-process" to ("find-process" to "general"),
        "sniffing" to ("sniffing" to "general"),
        "unified-delay" to ("unified-delay" to "general"),
        "allow-lan" to ("allow-lan" to "general"),
        "tun-enable" to ("tun.enable" to "tun"),
        "stats-persist" to ("stats.persist" to "stats"),
        "stats-connections" to ("stats.connections" to "stats"),
        "stats-apps" to ("stats.apps" to "stats"),
        "stats-users" to ("stats.users" to "stats"),
        "stats-history" to ("stats.history" to "stats")
    )

    fun configDbFile(context: Context): File = File(VpnCore.workDir(context), "config.db")

    fun readStoredEnabled(context: Context, liveConfig: JSONObject? = null): Boolean {
        if (liveConfig != null && liveConfig.has("persist-runtime-config")) {
            return liveConfig.optBoolean("persist-runtime-config", false)
        }
        readOfflinePersistFlag(context)?.let { return it }
        return VpnCore.persistRuntimeConfigOption(context) ?: false
    }

    @Throws(IOException::class)
    fun setPersistEnabled(activity: MainActivity, enabled: Boolean): ApplyResult {
        VpnCore.setProfileOption(activity, "persist-runtime-config", enabled)

        var runtimeWarn: String? = null
        if (VpnCore.profile(activity).isFile) {
            try {
                VpnCore.writeRuntime(activity, VpnCore.vpnMode(activity))
            } catch (e: Exception) {
                runtimeWarn = MainActivity.message(e)
            }
        }

        val patchBody = JSONObject().put("persist-runtime-config", enabled).toString()
        return try {
            val res = activity.api().call("PATCH", "/configs", patchBody, 10000)
            if (res.ok()) {
                if (runtimeWarn != null) {
                    ApplyResult(enabled, ApplyOutcome.LIVE_WITH_RUNTIME_WARN, runtimeWarn)
                } else {
                    ApplyResult(enabled, ApplyOutcome.LIVE)
                }
            } else {
                ApplyResult(enabled, ApplyOutcome.PATCH_REJECTED, res.error())
            }
        } catch (_: IOException) {
            writeOfflinePersistFlagIfDbExists(activity, enabled)
            ApplyResult(enabled, ApplyOutcome.SAVED_FOR_NEXT_START)
        }
    }

    fun feedbackMessage(context: Context, result: ApplyResult): String = when (result.outcome) {
        ApplyOutcome.LIVE -> context.getString(
            if (result.enabled) R.string.persist_saved_live_on else R.string.persist_saved_live_off
        )
        ApplyOutcome.SAVED_FOR_NEXT_START -> context.getString(R.string.persist_saved_next)
        ApplyOutcome.LIVE_WITH_RUNTIME_WARN ->
            context.getString(R.string.persist_saved_warn, result.detail ?: "")
        ApplyOutcome.PATCH_REJECTED ->
            context.getString(R.string.persist_patch_failed, result.detail ?: "")
    }

    fun fetchSnapshot(activity: MainActivity): Snapshot {
        return try {
            val json = activity.api().json("/configs/overrides")
            parseLiveSnapshot(json)
        } catch (_: Exception) {
            readOfflineSnapshot(activity)
        }
    }

    @Throws(IOException::class)
    fun deleteOverride(activity: MainActivity, key: String): Snapshot {
        val encoded = URLEncoder.encode(key, "UTF-8").replace("+", "%20")
        return try {
            val res = activity.api().call("DELETE", "/configs/overrides/$encoded", null, 10000)
            if (!res.ok()) throw OverrideHttpException(res.error())
            parseLiveSnapshot(res.json())
        } catch (e: OverrideHttpException) {
            throw IOException(e.message, e)
        } catch (_: IOException) {
            deleteOfflineOverride(activity, key)
            readOfflineSnapshot(activity)
        }
    }

    @Throws(IOException::class)
    fun clearAllOverrides(activity: MainActivity): Snapshot {
        return try {
            val res = activity.api().call("DELETE", "/configs/overrides", null, 10000)
            if (!res.ok()) throw OverrideHttpException(res.error())
            parseLiveSnapshot(res.json())
        } catch (e: OverrideHttpException) {
            throw IOException(e.message, e)
        } catch (_: IOException) {
            clearOfflineOverrides(activity)
            readOfflineSnapshot(activity)
        }
    }

    private class OverrideHttpException(message: String) : IOException(message)

    private fun parseLiveSnapshot(json: JSONObject): Snapshot {
        val persistEnabled = json.optBoolean("persist_enabled", false)
        val yamlDefault = if (json.has("yaml_default")) json.optBoolean("yaml_default", false) else null
        val arr = json.optJSONArray("items") ?: JSONArray()
        val items = ArrayList<OverrideItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val key = obj.optString("key", "").trim()
            if (key.isEmpty()) continue
            val category = obj.optString("category", "general")
            val valText = formatJsonValue(obj.opt("value"))
            val baseText = if (obj.has("base_value") && !obj.isNull("base_value")) {
                formatJsonValue(obj.opt("base_value"))
            } else {
                null
            }
            items.add(
                OverrideItem(
                    key = key,
                    category = category,
                    valueText = valText,
                    baseValueText = baseText,
                    active = obj.optBoolean("active", persistEnabled),
                    updatedAtSec = obj.optLong("updated_at", 0L)
                )
            )
        }
        val count = json.optInt("count", items.size)
        return Snapshot(
            persistEnabled = persistEnabled,
            yamlDefault = yamlDefault,
            count = count,
            items = items,
            live = true
        )
    }

    private fun readOfflinePersistFlag(context: Context): Boolean? {
        val file = configDbFile(context)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                db.rawQuery(
                    "SELECT value FROM runtime_config WHERE key = 'persist-runtime-config' LIMIT 1",
                    null
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        parseRawBool(cursor.getString(0))
                    } else {
                        null
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeOfflinePersistFlagIfDbExists(context: Context, enabled: Boolean) {
        val file = configDbFile(context)
        if (!file.isFile || file.length() <= 0L) return
        try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                val nowSec = System.currentTimeMillis() / 1000L
                db.execSQL(
                    "INSERT INTO runtime_config (key, value, updated_at) VALUES (?, ?, ?) " +
                        "ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
                    arrayOf<Any>("persist-runtime-config", if (enabled) "true" else "false", nowSec)
                )
            }
        } catch (_: Exception) {
        }
    }

    fun readOfflineSnapshot(context: Context): Snapshot {
        val fallbackPersist = VpnCore.persistRuntimeConfigOption(context) ?: false
        val file = configDbFile(context)
        if (!file.isFile || file.length() <= 0L) {
            return Snapshot(
                persistEnabled = fallbackPersist,
                yamlDefault = null,
                count = 0,
                items = emptyList(),
                live = false
            )
        }
        return try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                var persistFlag: Boolean? = null
                val rawRows = ArrayList<Triple<String, String, Long>>()
                db.rawQuery(
                    "SELECT key, value, updated_at FROM runtime_config ORDER BY key ASC",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val k = cursor.getString(0) ?: continue
                        val v = cursor.getString(1) ?: ""
                        val ts = cursor.getLong(2).coerceAtLeast(0L)
                        if (k == "persist-runtime-config") {
                            persistFlag = parseRawBool(v)
                        } else {
                            rawRows.add(Triple(k, v, ts))
                        }
                    }
                }
                val persistEnabled = persistFlag ?: fallbackPersist
                val items = ArrayList<OverrideItem>()
                for ((dbKey, rawVal, ts) in rawRows) {
                    val direct = DIRECT_DB_TO_KEY[dbKey]
                    if (direct != null) {
                        items.add(
                            OverrideItem(
                                key = direct.first,
                                category = direct.second,
                                valueText = formatRawScalar(rawVal),
                                baseValueText = null,
                                active = persistEnabled,
                                updatedAtSec = ts
                            )
                        )
                    } else if (dbKey == "dns-patch") {
                        expandJsonPatch(rawVal, DNS_PATCH_FIELDS, "dns", persistEnabled, ts, items)
                    } else if (dbKey == "tun-patch") {
                        expandJsonPatch(rawVal, TUN_PATCH_FIELDS, "tun", persistEnabled, ts, items)
                    }
                }
                items.sortBy { it.key }
                Snapshot(
                    persistEnabled = persistEnabled,
                    yamlDefault = null,
                    count = items.size,
                    items = items,
                    live = false
                )
            }
        } catch (_: Exception) {
            Snapshot(
                persistEnabled = fallbackPersist,
                yamlDefault = null,
                count = 0,
                items = emptyList(),
                live = false
            )
        }
    }

    private fun expandJsonPatch(
        rawJson: String,
        fieldMap: Map<String, String>,
        category: String,
        active: Boolean,
        ts: Long,
        out: MutableList<OverrideItem>
    ) {
        val obj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return
        }
        for ((jsonField, canonicalKey) in fieldMap) {
            if (!obj.has(jsonField) || obj.isNull(jsonField)) continue
            out.add(
                OverrideItem(
                    key = canonicalKey,
                    category = category,
                    valueText = formatJsonValue(obj.opt(jsonField)),
                    baseValueText = null,
                    active = active,
                    updatedAtSec = ts
                )
            )
        }
    }

    private fun deleteOfflineOverride(context: Context, canonicalKey: String) {
        val file = configDbFile(context)
        if (!file.isFile || file.length() <= 0L) return
        val directDbKey = DIRECT_DB_TO_KEY.entries.firstOrNull { it.value.first == canonicalKey }?.key
        val dnsField = DNS_PATCH_FIELDS.entries.firstOrNull { it.value == canonicalKey }?.key
        val tunField = TUN_PATCH_FIELDS.entries.firstOrNull { it.value == canonicalKey }?.key

        try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                if (directDbKey != null) {
                    db.execSQL("DELETE FROM runtime_config WHERE key = ?", arrayOf<Any>(directDbKey))
                } else if (dnsField != null) {
                    removeJsonPatchField(db, "dns-patch", dnsField, DNS_PATCH_FIELDS.keys)
                } else if (tunField != null) {
                    removeJsonPatchField(db, "tun-patch", tunField, TUN_PATCH_FIELDS.keys)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun removeJsonPatchField(
        db: SQLiteDatabase,
        rowKey: String,
        jsonField: String,
        knownFields: Set<String>
    ) {
        val raw = db.rawQuery(
            "SELECT value FROM runtime_config WHERE key = ? LIMIT 1",
            arrayOf(rowKey)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: return

        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        obj.remove(jsonField)
        val hasRemaining = knownFields.any { f -> obj.has(f) && !obj.isNull(f) }
        if (!hasRemaining) {
            db.execSQL("DELETE FROM runtime_config WHERE key = ?", arrayOf<Any>(rowKey))
        } else {
            val nowSec = System.currentTimeMillis() / 1000L
            db.execSQL(
                "UPDATE runtime_config SET value = ?, updated_at = ? WHERE key = ?",
                arrayOf<Any>(obj.toString(), nowSec, rowKey)
            )
        }
    }

    private fun clearOfflineOverrides(context: Context) {
        val file = configDbFile(context)
        if (!file.isFile || file.length() <= 0L) return
        try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                db.execSQL("DELETE FROM runtime_config WHERE key != 'persist-runtime-config'")
            }
        } catch (_: Exception) {
        }
    }

    private fun parseRawBool(raw: String?): Boolean? {
        return when (raw?.trim()?.lowercase()) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private fun formatRawScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            return trimmed.substring(1, trimmed.length - 1)
        }
        return trimmed
    }

    fun formatJsonValue(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return "null"
        if (value is JSONArray) {
            if (value.length() == 0) return "[]"
            val parts = ArrayList<String>(value.length())
            for (i in 0 until value.length()) {
                parts.add(formatJsonValue(value.opt(i)))
            }
            return parts.joinToString(", ")
        }
        return value.toString()
    }

    fun categoryLabel(context: Context, category: String): String = when (category) {
        "stats" -> context.getString(R.string.persist_cat_stats)
        "tun" -> context.getString(R.string.persist_cat_tun)
        "dns" -> context.getString(R.string.persist_cat_dns)
        else -> context.getString(R.string.persist_cat_general)
    }

    fun keyDisplayName(context: Context, key: String): String = when (key) {
        "mode" -> "Mode"
        "log-level" -> "Log Level"
        "find-process" -> context.getString(R.string.core_find_process_mode)
        "sniffing" -> context.getString(R.string.core_sniffing)
        "unified-delay" -> "Unified Delay"
        "allow-lan" -> context.getString(R.string.core_allow_lan)
        "tun.enable" -> context.getString(R.string.core_tun_enable)
        "tun.stack" -> context.getString(R.string.core_tun_stack)
        "tun.mtu" -> "TUN MTU"
        "tun.auto-route" -> "TUN Auto Route"
        "tun.linux.auto-redirect" -> "TUN Auto Redirect"
        "tun.strict-route" -> "TUN Strict Route"
        "tun.endpoint-independent-nat" -> "Endpoint-Independent NAT"
        "tun.forward-icmp" -> "Forward ICMP"
        "stats.persist" -> context.getString(R.string.stats_opt_persist)
        "stats.connections" -> context.getString(R.string.stats_opt_connections)
        "stats.apps" -> context.getString(R.string.stats_opt_apps)
        "stats.users" -> context.getString(R.string.stats_opt_users)
        "dns.enable" -> "DNS Server"
        "dns.ipv6" -> "DNS IPv6"
        "dns.mode" -> "DNS Mode"
        "dns.prefer" -> "DNS Prefer"
        "dns.dns-hijack" -> context.getString(R.string.vpn_dns_hijack)
        "dns.ns" -> "DNS Nameservers"
        "dns.base-ns" -> "Base NS"
        "dns.proxy-ns" -> "Proxy NS"
        "dns.update-ns" -> "Update NS"
        "dns.cache.algorithm" -> "DNS Cache Algorithm"
        "dns.fake-ip.ipv4-range" -> "Fake-IP IPv4"
        "dns.fake-ip.ipv6-range" -> "Fake-IP IPv6"
        "dns.fake-ip.mode" -> "Fake-IP Allocation"
        else -> key
    }
}
