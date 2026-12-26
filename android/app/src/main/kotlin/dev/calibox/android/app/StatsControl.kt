package dev.calibox.android.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Shared coordinator for native `calibox-core` traffic statistics:
 * - Parses and persists `stats.{persist,connections,apps,users,history}` flags
 * - Applies changes via `profile-options.json`, `writeRuntime`, and hot `PATCH /configs`
 * - Reads / clears persisted `stat.db` read-only when the controller is offline
 */
internal object StatsControl {

    data class Flags(
        val persist: Boolean,
        val connections: Boolean,
        val apps: Boolean,
        val users: Boolean,
        val history: Boolean? = null
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("persist", persist)
            .put("connections", connections)
            .put("apps", apps)
            .put("users", users)
            .apply { history?.let { put("history", it) } }

        fun toPatchJson(): String = JSONObject().put("stats", toJson()).toString()
    }

    enum class ApplyOutcome {
        LIVE,
        SAVED_FOR_NEXT_START,
        LIVE_WITH_RUNTIME_WARN,
        PATCH_REJECTED
    }

    data class ApplyResult(
        val flags: Flags,
        val outcome: ApplyOutcome,
        val detail: String? = null
    )

    fun fromConfig(config: JSONObject?): Flags? {
        val obj = config?.optJSONObject("stats") ?: return null
        return Flags(
            persist = obj.optBoolean("persist", false),
            connections = obj.optBoolean("connections", true),
            apps = obj.optBoolean("apps", true),
            users = obj.optBoolean("users", false),
            history = if (obj.has("history")) obj.optBoolean("history") else null
        )
    }

    fun readStored(context: Context, liveStatsObj: JSONObject? = null): Flags {
        val stored = VpnCore.options(context)
        val fallbackPersist = stored.optBoolean("stats-persist", false)
        val fallbackConns = stored.optBoolean("stats-connections", true)
        val fallbackApps = stored.optBoolean("stats-apps", true)
        val fallbackUsers = stored.optBoolean("stats-users", false)
        return Flags(
            persist = liveStatsObj?.optBoolean("persist", fallbackPersist) ?: fallbackPersist,
            connections = liveStatsObj?.optBoolean("connections", fallbackConns) ?: fallbackConns,
            apps = liveStatsObj?.optBoolean("apps", fallbackApps) ?: fallbackApps,
            users = liveStatsObj?.optBoolean("users", fallbackUsers) ?: fallbackUsers,
            history = when {
                liveStatsObj?.has("history") == true -> liveStatsObj.optBoolean("history")
                stored.has("stats-history") -> stored.optBoolean("stats-history")
                else -> null
            }
        )
    }

    @Throws(IOException::class)
    fun apply(activity: MainActivity, flags: Flags): ApplyResult {
        val updates = HashMap<String?, Any?>()
        updates["stats-persist"] = flags.persist
        updates["stats-connections"] = flags.connections
        updates["stats-apps"] = flags.apps
        updates["stats-users"] = flags.users
        flags.history?.let { updates["stats-history"] = it }
        VpnCore.setProfileOptions(activity, updates)

        var runtimeWarn: String? = null
        if (VpnCore.profile(activity).isFile) {
            try {
                VpnCore.writeRuntime(activity, VpnCore.vpnMode(activity))
            } catch (e: Exception) {
                runtimeWarn = MainActivity.message(e)
            }
        }

        return try {
            val res = activity.api().call("PATCH", "/configs", flags.toPatchJson(), 10000)
            if (res.ok()) {
                if (runtimeWarn != null) {
                    ApplyResult(flags, ApplyOutcome.LIVE_WITH_RUNTIME_WARN, runtimeWarn)
                } else {
                    ApplyResult(flags, ApplyOutcome.LIVE)
                }
            } else {
                ApplyResult(flags, ApplyOutcome.PATCH_REJECTED, res.error())
            }
        } catch (_: IOException) {
            ApplyResult(flags, ApplyOutcome.SAVED_FOR_NEXT_START)
        }
    }

    fun feedbackMessage(context: Context, result: ApplyResult): String = when (result.outcome) {
        ApplyOutcome.LIVE -> context.getString(R.string.stats_settings_saved_live)
        ApplyOutcome.SAVED_FOR_NEXT_START -> context.getString(R.string.stats_settings_saved_next)
        ApplyOutcome.LIVE_WITH_RUNTIME_WARN ->
            context.getString(R.string.stats_settings_saved_warn, result.detail ?: "")
        ApplyOutcome.PATCH_REJECTED ->
            context.getString(R.string.stats_settings_patch_failed, result.detail ?: "")
    }

    fun statDbFile(context: Context): File = File(VpnCore.workDir(context), "stat.db")

    fun readOfflineTotals(context: Context): Pair<Long, Long>? {
        val file = statDbFile(context)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                var up = 0L
                var down = 0L
                db.rawQuery("SELECT key, value FROM stat_meta", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0) ?: continue
                        val value = cursor.getLong(1).coerceAtLeast(0L)
                        when (key) {
                            "global_up" -> up = value
                            "global_down" -> down = value
                        }
                    }
                }
                if (up == 0L && down == 0L) null else Pair(down, up)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun readOfflineSnapshot(context: Context): JSONObject? {
        val file = statDbFile(context)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            ).use { db ->
                var globalUp = 0L
                var globalDown = 0L
                var closedTotal = 0L
                var updatedAt = 0L
                db.rawQuery("SELECT key, value FROM stat_meta", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0) ?: continue
                        val value = cursor.getLong(1).coerceAtLeast(0L)
                        when (key) {
                            "global_up" -> globalUp = value
                            "global_down" -> globalDown = value
                            "closed_total" -> closedTotal = value
                            "updated_at" -> updatedAt = value
                        }
                    }
                }

                val apps = JSONArray()
                val users = JSONArray()
                val outbounds = JSONArray()
                val domains = JSONArray()
                val inbounds = JSONArray()
                db.rawQuery(
                    "SELECT dimension, key, upload, download, connections, uid, process FROM stat_buckets",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val dim = cursor.getString(0) ?: continue
                        val key = cursor.getString(1) ?: continue
                        val item = JSONObject()
                            .put("key", key)
                            .put("upload", cursor.getLong(2).coerceAtLeast(0L))
                            .put("download", cursor.getLong(3).coerceAtLeast(0L))
                            .put("connections", cursor.getLong(4).coerceAtLeast(0L))
                            .put("active", 0L)
                        if (!cursor.isNull(5)) item.put("uid", cursor.getLong(5))
                        if (!cursor.isNull(6)) item.put("process", cursor.getString(6))
                        when (dim) {
                            "apps" -> apps.put(item)
                            "users" -> users.put(item)
                            "outbounds" -> outbounds.put(item)
                            "domains" -> domains.put(item)
                            "inbounds" -> inbounds.put(item)
                        }
                    }
                }

                JSONObject()
                    .put("uploadTotal", globalUp)
                    .put("downloadTotal", globalDown)
                    .put("up", 0L)
                    .put("down", 0L)
                    .put("activeConnections", 0L)
                    .put("closedConnections", closedTotal)
                    .put("totalConnections", closedTotal)
                    .put("updatedAt", updatedAt)
                    .put("offline", true)
                    .put("config", readStored(context).toJson())
                    .put("apps", apps)
                    .put("users", users)
                    .put("outbounds", outbounds)
                    .put("domains", domains)
                    .put("inbounds", inbounds)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clearOfflineDb(context: Context): Boolean {
        val dir = VpnCore.workDir(context)
        var removedAny = false
        for (name in arrayOf("stat.db", "stat.db-wal", "stat.db-shm")) {
            val f = File(dir, name)
            if (f.exists() && f.delete()) removedAny = true
        }
        return removedAny
    }
}
