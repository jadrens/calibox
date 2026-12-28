package dev.calibox.android.app

import dev.calibox.android.AtomicFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Per-network-fingerprint node probe history and stability scoring (success rate, P50, P95, jitter).
 * Matches Calibox Desktop's `src-tauri/src/network.rs` storage and grading semantics.
 */
internal object NodeHealth {
    const val MAX_NETWORK_BUCKETS: Int = 16
    const val MAX_NODES_PER_BUCKET: Int = 300
    const val MAX_SAMPLES_PER_NODE: Int = 20

    data class ProbeSample(val tsMs: Long, val delayMs: Int)

    data class Summary(
        val samples: Int,
        val successCount: Int,
        val successRate: Int,
        val p50Ms: Int?,
        val p95Ms: Int?,
        val jitterMs: Int?,
        val grade: String
    )

    fun computeSummary(samples: List<ProbeSample>): Summary? {
        if (samples.isEmpty()) return null
        val total = samples.size
        val okDelays = samples.asSequence().filter { it.delayMs > 0 }.map { it.delayMs }.sorted().toList()
        val successCount = okDelays.size
        val successRate = minOf(100, (successCount * 100 + total / 2) / total)

        val p50: Int?
        val p95: Int?
        val jitter: Int?
        if (okDelays.isEmpty()) {
            p50 = null
            p95 = null
            jitter = null
        } else {
            p50 = percentileSorted(okDelays, 50)
            p95 = percentileSorted(okDelays, 95)
            jitter = maxOf(0, p95 - p50)
        }

        val grade = when {
            successRate < 50 -> "bad"
            successRate >= 85 && (jitter ?: 0) <= 150 && (p50 ?: Int.MAX_VALUE) <= 400 -> "good"
            else -> "warn"
        }
        return Summary(
            samples = total,
            successCount = successCount,
            successRate = successRate,
            p50Ms = p50,
            p95Ms = p95,
            jitterMs = jitter,
            grade = grade
        )
    }

    private fun percentileSorted(sorted: List<Int>, pct: Int): Int {
        if (sorted.size == 1) return sorted[0]
        val idx = ((sorted.size - 1) * pct + 50) / 100
        return sorted[minOf(sorted.size - 1, idx)]
    }

    @Synchronized
    fun loadSummaries(storeFile: File, fingerprint: String): Map<String, Summary> {
        val fp = fingerprint.trim()
        if (fp.isEmpty() || fp == "offline" || !storeFile.isFile) return emptyMap()
        val root = readStoreJson(storeFile)
        val buckets = root.optJSONObject("buckets") ?: return emptyMap()
        val bucket = buckets.optJSONObject(fp) ?: return emptyMap()
        val nodesObj = bucket.optJSONObject("nodes") ?: return emptyMap()
        return summarizeBucketNodes(nodesObj)
    }

    @Synchronized
    fun recordProbes(
        storeFile: File,
        fingerprint: String,
        probes: Map<String, Int>,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Summary> {
        val fp = fingerprint.trim()
        if (fp.isEmpty() || fp == "offline" || probes.isEmpty()) return emptyMap()
        val root = readStoreJson(storeFile)
        root.put("version", 1)
        val buckets = root.optJSONObject("buckets") ?: JSONObject().also { root.put("buckets", it) }
        val bucket = buckets.optJSONObject(fp) ?: JSONObject().also { buckets.put(fp, it) }
        bucket.put("updatedMs", nowMs)
        val nodesObj = bucket.optJSONObject("nodes") ?: JSONObject().also { bucket.put("nodes", it) }

        for ((rawNode, delayMs) in probes) {
            val node = rawNode.trim()
            if (node.isEmpty()) continue
            val arr = nodesObj.optJSONArray(node) ?: JSONArray()
            arr.put(JSONObject().put("tsMs", nowMs).put("delayMs", maxOf(0, delayMs)))
            if (arr.length() > MAX_SAMPLES_PER_NODE) {
                val trimmed = JSONArray()
                val start = arr.length() - MAX_SAMPLES_PER_NODE
                for (i in start until arr.length()) trimmed.put(arr.opt(i))
                nodesObj.put(node, trimmed)
            } else {
                nodesObj.put(node, arr)
            }
        }

        // Cap nodes per bucket
        val nodeKeys = ArrayList<String>()
        val nkIter = nodesObj.keys()
        while (nkIter.hasNext()) nodeKeys.add(nkIter.next())
        if (nodeKeys.size > MAX_NODES_PER_BUCKET) {
            nodeKeys.sort()
            val drop = nodeKeys.size - MAX_NODES_PER_BUCKET
            for (i in 0 until drop) nodesObj.put(nodeKeys[i], null)
        }

        // Cap total network fingerprint buckets by updatedMs
        val bucketAges = ArrayList<Pair<Long, String>>()
        val bkIter = buckets.keys()
        while (bkIter.hasNext()) {
            val k = bkIter.next()
            val ts = buckets.optJSONObject(k)?.optLong("updatedMs", 0L) ?: 0L
            bucketAges.add(ts to k)
        }
        if (bucketAges.size > MAX_NETWORK_BUCKETS) {
            bucketAges.sortBy { it.first }
            val drop = bucketAges.size - MAX_NETWORK_BUCKETS
            for (i in 0 until drop) buckets.put(bucketAges[i].second, null)
        }

        try {
            val parent = storeFile.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            AtomicFiles.write(storeFile, root.toString())
        } catch (_: IOException) {
        }

        return summarizeBucketNodes(nodesObj)
    }

    @Synchronized
    fun clear(storeFile: File) {
        if (storeFile.isFile) storeFile.delete()
    }

    private fun readStoreJson(storeFile: File): JSONObject {
        if (!storeFile.isFile) return JSONObject()
        return try {
            val bytes = storeFile.readBytes()
            JSONObject(String(bytes, StandardCharsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun summarizeBucketNodes(nodesObj: JSONObject): Map<String, Summary> {
        val out = LinkedHashMap<String, Summary>()
        val iter = nodesObj.keys()
        while (iter.hasNext()) {
            val node = iter.next()
            val arr = nodesObj.optJSONArray(node) ?: continue
            val samples = ArrayList<ProbeSample>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                samples.add(
                    ProbeSample(
                        tsMs = item.optLong("tsMs", 0L),
                        delayMs = item.optInt("delayMs", 0)
                    )
                )
            }
            computeSummary(samples)?.let { out[node] = it }
        }
        return out
    }
}
