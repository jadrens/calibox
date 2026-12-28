package dev.calibox.android

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Pure JVM parsing, formatting, log-tail scanning, and cross-process snapshot helpers for
 * startup rule database (`geosite.dat`, `geoip.dat`, `ASN.mmdb`) downloads.
 */
internal object GeoDownloadState {
    const val SNAPSHOT_TTL_MS: Long = 90_000L
    private const val MAX_LOG_SCAN_BYTES: Long = 256L * 1024L

    data class Record(val file: String, val received: Long, val total: Long)

    data class DaemonGeoStatus(val preparing: Boolean, val download: Record?)

    data class LogScan(
        val nextOffset: Long,
        val hasUpdate: Boolean,
        val latest: Record?,
        val sawActivity: Boolean
    )

    private fun extractField(fields: String, name: String): String? {
        val prefix = "$name="
        for (raw in fields.trim().split(Regex("\\s+"))) {
            if (raw.startsWith(prefix)) {
                val value = raw.substring(prefix.length).trim().trim('"')
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    fun parseDownloadLine(line: String): Record? {
        val marker = "downloading a missing database"
        val idx = line.indexOf(marker)
        if (idx < 0) return null
        val fields = line.substring(idx + marker.length)
        val file = extractField(fields, "file") ?: return null
        val received = extractField(fields, "received")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val total = extractField(fields, "total")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return Record(file, received, total)
    }

    fun parseInstalledLine(line: String): String? {
        val marker = "database installed"
        val idx = line.indexOf(marker)
        if (idx < 0) return null
        val fields = line.substring(idx + marker.length)
        return extractField(fields, "file")
    }

    fun percent(received: Long, total: Long): Int? {
        if (total <= 0L) return null
        return ((received.coerceAtLeast(0L) * 100L) / total).toInt().coerceIn(0, 100)
    }

    fun permille(received: Long, total: Long): Int? {
        if (total <= 0L) return null
        return ((received.coerceAtLeast(0L) * 1000L) / total).toInt().coerceIn(0, 1000)
    }

    fun formatDetail(
        received: Long,
        total: Long,
        formatBytes: (Long) -> String,
        connectingText: String
    ): String {
        val pct = percent(received, total)
        return when {
            received > 0L && pct != null -> "${formatBytes(received)} / ${formatBytes(total)} ($pct%)"
            received > 0L -> formatBytes(received)
            else -> connectingText
        }
    }

    fun writeSnapshot(
        snapshotFile: File,
        record: Record?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (record == null) {
            snapshotFile.delete()
            return
        }
        try {
            val parent = snapshotFile.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            val payload = JSONObject()
                .put("file", record.file)
                .put("received", record.received)
                .put("total", record.total)
                .put("ts", nowMs)
                .toString()
            AtomicFiles.write(snapshotFile, payload)
        } catch (_: Exception) {
        }
    }

    fun readSnapshot(
        snapshotFile: File,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = SNAPSHOT_TTL_MS
    ): Record? {
        if (!snapshotFile.isFile) return null
        return try {
            val raw = snapshotFile.readText(StandardCharsets.UTF_8)
            val obj = JSONObject(raw)
            val file = obj.optString("file", "").trim()
            val ts = obj.optLong("ts", 0L)
            if (file.isEmpty() || ts <= 0L || nowMs - ts > ttlMs) {
                snapshotFile.delete()
                null
            } else {
                Record(
                    file,
                    obj.optLong("received", 0L).coerceAtLeast(0L),
                    obj.optLong("total", 0L).coerceAtLeast(0L)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseDaemonStatus(jsonText: String): DaemonGeoStatus {
        return try {
            val obj = JSONObject(jsonText)
            val preparing = obj.optBoolean("preparing", false)
            val gd = obj.optJSONObject("geo_download")
            val record = gd?.let {
                val file = it.optString("file", "").trim()
                if (file.isNotEmpty()) {
                    Record(
                        file,
                        it.optLong("received", 0L).coerceAtLeast(0L),
                        it.optLong("total", 0L).coerceAtLeast(0L)
                    )
                } else null
            }
            DaemonGeoStatus(preparing || record != null, record)
        } catch (_: JSONException) {
            DaemonGeoStatus(false, null)
        }
    }

    fun scanLogTail(logFile: File, offset: Long): LogScan {
        if (!logFile.isFile) return LogScan(offset, false, null, false)
        return try {
            RandomAccessFile(logFile, "r").use { raf ->
                val len = raf.length()
                var start = if (len < offset) 0L else offset
                if (len == start) return LogScan(start, false, null, false)
                if (len - start > MAX_LOG_SCAN_BYTES) {
                    start = len - MAX_LOG_SCAN_BYTES
                }
                val readLen = (len - start).toInt()
                val buf = ByteArray(readLen)
                raf.seek(start)
                raf.readFully(buf)
                var lastNl = -1
                for (i in buf.indices.reversed()) {
                    if (buf[i] == '\n'.code.toByte()) {
                        lastNl = i
                        break
                    }
                }
                if (lastNl < 0) return LogScan(start, false, null, false)
                val complete = String(buf, 0, lastNl + 1, StandardCharsets.UTF_8)
                val nextOffset = start + lastNl + 1L
                var hasUpdate = false
                var latest: Record? = null
                var sawActivity = false
                for (line in complete.split('\n')) {
                    if (line.isEmpty()) continue
                    val dl = parseDownloadLine(line)
                    if (dl != null) {
                        sawActivity = true
                        hasUpdate = true
                        latest = dl
                    } else if (parseInstalledLine(line) != null) {
                        sawActivity = true
                        hasUpdate = true
                        latest = null
                    }
                }
                LogScan(nextOffset, hasUpdate, latest, sawActivity)
            }
        } catch (_: IOException) {
            LogScan(offset, false, null, false)
        }
    }
}
