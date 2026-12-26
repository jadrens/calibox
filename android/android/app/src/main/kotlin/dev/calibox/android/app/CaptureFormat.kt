package dev.calibox.android.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Pure formatting utilities for CapturePage:
 * - JSON and x-www-form-urlencoded pretty-printing
 * - Wireshark-style 16-byte Hex + ASCII dump
 * - Shell-safe cURL command synthesis
 * - HAR 1.2 archive builder
 */
internal object CaptureFormat {

    fun decodeBodyBytes(body: String?, encoding: String?): ByteArray {
        if (body.isNullOrEmpty() || encoding == "none") return ByteArray(0)
        return if (encoding.equals("base64", ignoreCase = true)) {
            try {
                Base64.getDecoder().decode(body.trim())
            } catch (_: IllegalArgumentException) {
                body.toByteArray(StandardCharsets.UTF_8)
            }
        } else {
            body.toByteArray(StandardCharsets.UTF_8)
        }
    }

    fun headerValue(headers: JSONArray?, name: String): String {
        if (headers == null) return ""
        for (i in 0 until headers.length()) {
            val pair = headers.optJSONArray(i) ?: continue
            if (pair.optString(0).equals(name, ignoreCase = true)) {
                return pair.optString(1, "")
            }
        }
        return ""
    }

    fun formatHeaders(headers: JSONArray?, filterKeyword: String = ""): String {
        if (headers == null || headers.length() == 0) return ""
        val needle = filterKeyword.trim().lowercase(Locale.ROOT)
        val sb = StringBuilder()
        for (i in 0 until headers.length()) {
            val pair = headers.optJSONArray(i) ?: continue
            val k = pair.optString(0, "")
            val v = pair.optString(1, "")
            val line = "$k: $v"
            if (needle.isEmpty() || line.lowercase(Locale.ROOT).contains(needle)) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        return sb.toString()
    }

    fun prettyBody(body: String?, encoding: String?, contentType: String?): String {
        if (body.isNullOrEmpty() || encoding == "none") return ""
        val ct = (contentType ?: "").lowercase(Locale.ROOT)
        val text = if (encoding.equals("base64", ignoreCase = true)) {
            val bytes = decodeBodyBytes(body, encoding)
            if (looksPrintableUtf8(bytes)) {
                String(bytes, StandardCharsets.UTF_8)
            } else {
                return "[Binary payload · ${bytes.size} B]"
            }
        } else {
            body
        }

        val trimmed = text.trim()
        if (ct.contains("json") || trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (trimmed.startsWith("{")) return JSONObject(trimmed).toString(2)
                if (trimmed.startsWith("[")) return JSONArray(trimmed).toString(2)
            } catch (_: Exception) {
            }
        }

        if (ct.contains("x-www-form-urlencoded") ||
            (!trimmed.contains('\n') && !trimmed.contains(' ') && trimmed.contains('='))
        ) {
            val parts = trimmed.split('&')
            if (parts.isNotEmpty() && parts.all { it.contains('=') }) {
                val sb = StringBuilder()
                for (part in parts) {
                    val idx = part.indexOf('=')
                    val rawK = if (idx >= 0) part.substring(0, idx) else part
                    val rawV = if (idx >= 0) part.substring(idx + 1) else ""
                    val k = try {
                        URLDecoder.decode(rawK, "UTF-8")
                    } catch (_: Exception) {
                        rawK
                    }
                    val v = try {
                        URLDecoder.decode(rawV, "UTF-8")
                    } catch (_: Exception) {
                        rawV
                    }
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(k).append(" = ").append(v)
                }
                return sb.toString()
            }
        }
        return text
    }

    private fun looksPrintableUtf8(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        val sample = minOf(bytes.size, 512)
        var control = 0
        for (i in 0 until sample) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F)) control++
        }
        return control * 20 <= sample
    }

    fun hexDump(bytes: ByteArray, maxBytes: Int = 16384): String {
        if (bytes.isEmpty()) return ""
        val limit = minOf(bytes.size, maxBytes)
        val sb = StringBuilder((limit / 16 + 2) * 76)
        var offset = 0
        while (offset < limit) {
            val lineLen = minOf(16, limit - offset)
            sb.append(String.format(Locale.ROOT, "%08x  ", offset))
            for (i in 0 until 16) {
                if (i < lineLen) {
                    sb.append(String.format(Locale.ROOT, "%02x ", bytes[offset + i].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
                if (i == 7) sb.append(' ')
            }
            sb.append(" |")
            for (i in 0 until lineLen) {
                val c = bytes[offset + i].toInt() and 0xFF
                sb.append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
            sb.append('|')
            offset += 16
            if (offset < limit) sb.append('\n')
        }
        if (bytes.size > maxBytes) {
            sb.append("\n… (+").append(bytes.size - maxBytes).append(" bytes truncated)")
        }
        return sb.toString()
    }

    private fun shellSingleQuote(s: String): String {
        return "'" + s.replace("'", "'\\''") + "'"
    }

    fun toCurl(detail: JSONObject): String {
        val method = detail.optString("method", "GET").ifEmpty { "GET" }
        val url = fullUrl(detail)
        val sb = StringBuilder("curl -i")
        if (!method.equals("GET", ignoreCase = true)) {
            sb.append(" -X ").append(shellSingleQuote(method))
        }
        sb.append(' ').append(shellSingleQuote(url))

        val headers = detail.optJSONArray("request_headers")
        if (headers != null) {
            for (i in 0 until headers.length()) {
                val pair = headers.optJSONArray(i) ?: continue
                val k = pair.optString(0, "")
                val v = pair.optString(1, "")
                if (k.isEmpty() || k.equals("content-length", ignoreCase = true)) continue
                sb.append(" \\\n  -H ").append(shellSingleQuote("$k: $v"))
            }
        }

        val body = detail.optString("request_body", "")
        val enc = detail.optString("request_body_encoding", "none")
        if (body.isNotEmpty() && enc != "none") {
            if (enc.equals("utf8", ignoreCase = true)) {
                sb.append(" \\\n  --data-raw ").append(shellSingleQuote(body))
            } else if (enc.equals("base64", ignoreCase = true)) {
                val decoded = decodeBodyBytes(body, enc)
                if (looksPrintableUtf8(decoded)) {
                    sb.append(" \\\n  --data-raw ")
                        .append(shellSingleQuote(String(decoded, StandardCharsets.UTF_8)))
                } else {
                    sb.append(" \\\n  # binary request body (${decoded.size} bytes, base64)")
                }
            }
        }
        return sb.toString()
    }

    fun fullUrl(item: JSONObject): String {
        val rawUrl = if (item.isNull("url")) "" else item.optString("url", "")
        if (rawUrl.contains("://")) {
            return rawUrl
        }
        val scheme = (if (item.isNull("scheme")) "" else item.optString("scheme", "https")).ifEmpty { "https" }
        val host = (if (item.isNull("host")) "" else item.optString("host", "localhost")).ifEmpty { "localhost" }
        val path = if (rawUrl.isEmpty()) "/" else if (rawUrl.startsWith("/")) rawUrl else "/$rawUrl"
        return "$scheme://$host$path"
    }

    fun toHar(exchanges: List<JSONObject>): String {
        val entries = JSONArray()
        for (ex in exchanges) {
            val reqHeaders = toHarHeaders(ex.optJSONArray("request_headers"))
            val resHeaders = toHarHeaders(ex.optJSONArray("response_headers"))
            val reqMime = headerValue(ex.optJSONArray("request_headers"), "content-type")
                .ifEmpty { "application/octet-stream" }
            val resMime = headerValue(ex.optJSONArray("response_headers"), "content-type")
                .ifEmpty { "application/octet-stream" }

            val reqObj = JSONObject()
                .put("method", ex.optString("method", "GET").ifEmpty { "GET" })
                .put("url", fullUrl(ex))
                .put("httpVersion", "HTTP/1.1")
                .put("cookies", JSONArray())
                .put("headers", reqHeaders)
                .put("queryString", JSONArray())
                .put("headersSize", -1)
                .put("bodySize", ex.optLong("request_size", 0L))

            val reqBody = ex.optString("request_body", "")
            val reqEnc = ex.optString("request_body_encoding", "none")
            if (reqBody.isNotEmpty() && reqEnc != "none") {
                val postData = JSONObject()
                    .put("mimeType", reqMime)
                    .put("text", reqBody)
                if (reqEnc == "base64") postData.put("comment", "base64")
                reqObj.put("postData", postData)
            }

            val resContent = JSONObject()
                .put("size", ex.optLong("response_size", 0L))
                .put("mimeType", resMime)
            val resBody = ex.optString("response_body", "")
            val resEnc = ex.optString("response_body_encoding", "none")
            if (resBody.isNotEmpty() && resEnc != "none") {
                resContent.put("text", resBody)
                if (resEnc == "base64") resContent.put("encoding", "base64")
            }

            val status = ex.optInt("status", 0)
            val resObj = JSONObject()
                .put("status", status)
                .put("statusText", httpStatusText(status))
                .put("httpVersion", "HTTP/1.1")
                .put("cookies", JSONArray())
                .put("headers", resHeaders)
                .put("content", resContent)
                .put("redirectURL", "")
                .put("headersSize", -1)
                .put("bodySize", ex.optLong("response_size", 0L))

            val duration = ex.optLong("duration_ms", 0L)
            val entry = JSONObject()
                .put("startedDateTime", ex.optString("timestamp", "1970-01-01T00:00:00Z"))
                .put("time", duration)
                .put("request", reqObj)
                .put("response", resObj)
                .put("cache", JSONObject())
                .put(
                    "timings",
                    JSONObject().put("send", 0).put("wait", duration).put("receive", 0)
                )
            ex.optJSONObject("metadata")?.let { meta ->
                entry.put("_caliboxMetadata", meta)
            }
            entries.put(entry)
        }

        val log = JSONObject()
            .put("version", "1.2")
            .put(
                "creator",
                JSONObject().put("name", "Calibox Android").put("version", "1.0")
            )
            .put("entries", entries)
        return JSONObject().put("log", log).toString(2)
    }

    private fun toHarHeaders(arr: JSONArray?): JSONArray {
        val out = JSONArray()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val pair = arr.optJSONArray(i) ?: continue
            out.put(
                JSONObject()
                    .put("name", pair.optString(0, ""))
                    .put("value", pair.optString(1, ""))
            )
        }
        return out
    }

    private fun httpStatusText(code: Int): String = when (code) {
        101 -> "Switching Protocols"
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> ""
    }

    fun cleanHost(rawHost: String?): String {
        val h = (rawHost ?: "").trim().lowercase(Locale.ROOT)
        if (h.isEmpty()) return ""
        if (h.startsWith("[")) {
            val end = h.indexOf(']')
            return if (end > 1) h.substring(1, end) else h
        }
        val colon = h.lastIndexOf(':')
        return if (colon > 0 && h.indexOf(':') == colon) h.substring(0, colon) else h
    }

    fun parentWildcard(cleanHost: String): String? {
        if (cleanHost.isEmpty() || cleanHost.all { it.isDigit() || it == '.' } || cleanHost.contains(':')) {
            return null
        }
        val labels = cleanHost.split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return null
        return if (labels.size >= 3) {
            "*." + labels.drop(1).joinToString(".")
        } else {
            "*.$cleanHost"
        }
    }
}
