package dev.calibox.android

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min

internal object CoreApi {
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val MAX_CONNECTIONS_STREAM_BYTES = 16 * 1024 * 1024
    private const val MAX_HEADER_BYTES = 16384

    fun request(
        port: Int, secret: String, path: String, method: String, body: String, timeoutMs: Int = 1500
    ): Response {
        if (port < 1 || port > 65535 || secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0) return Response(0, null)
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 1000)
                socket.setSoTimeout(timeoutMs)
                sendRequest(socket, secret, path, method, body)

                val input = socket.getInputStream()
                var bytes = ByteArray(4096)
                var size = 0
                var headerEnd = -1
                var code = 0
                var objectStart = -1
                var depth = 0
                var quoted = false
                var escaped = false
                var scanned = 0
                while (size < MAX_RESPONSE_BYTES) {
                    if (size == bytes.size) {
                        bytes = bytes.copyOf(min(MAX_RESPONSE_BYTES, bytes.size * 2))
                    }
                    val count = input.read(bytes, size, min(4096, bytes.size - size))
                    if (count < 0) break
                    val prevSize = size
                    size += count
                    if (headerEnd < 0) {
                        headerEnd = findHeaderEnd(bytes, max(0, prevSize - 3), size)
                        if (headerEnd < 0) {
                            if (size > MAX_HEADER_BYTES) return Response(0, null)
                            continue
                        }
                        code = parseStatusCode(bytes, headerEnd)
                        if (code == 204 || code >= 400) return Response(code, null)
                        if (isChunkedHeader(bytes, headerEnd)) {
                            // Streams such as /traffic never end, so take the first object, as below.
                            val rest = ByteArrayInputStream(bytes, headerEnd, size - headerEnd)
                            val json = firstObject(ChunkedStream(SequenceInputStream(rest, input)), MAX_RESPONSE_BYTES)
                                ?: return Response(code, null)
                            return Response(code, JSONObject(json))
                        }
                        scanned = headerEnd
                    }
                    for (i in scanned..<size) {
                        val ch = bytes[i]
                        if (objectStart < 0) {
                            if (ch != '{'.code.toByte()) continue
                            objectStart = i
                            depth = 1
                            continue
                        }
                        if (escaped) {
                            escaped = false
                            continue
                        }
                        if (quoted && ch == '\\'.code.toByte()) {
                            escaped = true
                            continue
                        }
                        if (ch == '"'.code.toByte()) {
                            quoted = !quoted
                            continue
                        }
                        if (!quoted && ch == '{'.code.toByte()) depth++
                        if (!quoted && ch == '}'.code.toByte() && --depth == 0) {
                            val json = String(bytes, objectStart, i + 1 - objectStart, StandardCharsets.UTF_8)
                            return Response(code, JSONObject(json))
                        }
                    }
                    scanned = size
                }
                return Response(code, null)
            }
        } catch (ignored: Exception) {
            return Response(0, null)
        }
    }

    /**
     * Counts active connections from GET /connections in constant memory without materializing
     * the JSON string or per-connection JSONObject tree. Returns null on transport/HTTP error.
     */
    fun countConnections(port: Int, secret: String): Int? {
        if (port < 1 || port > 65535 || secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0) return null
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 1000)
                socket.setSoTimeout(1500)
                sendRequest(socket, secret, "/connections", "GET", "")

                val input = socket.getInputStream()
                val headBuf = ByteArray(4096)
                var size = 0
                var headerEnd = -1
                while (headerEnd < 0) {
                    if (size >= headBuf.size) return null
                    val n = input.read(headBuf, size, headBuf.size - size)
                    if (n < 0) return null
                    val prev = size
                    size += n
                    headerEnd = findHeaderEnd(headBuf, max(0, prev - 3), size)
                }
                val code = parseStatusCode(headBuf, headerEnd)
                if (code != 200) return null
                val combined: InputStream = SequenceInputStream(
                    ByteArrayInputStream(headBuf, headerEnd, size - headerEnd),
                    input
                )
                val bodyStream: InputStream = if (isChunkedHeader(headBuf, headerEnd)) {
                    ChunkedStream(combined)
                } else {
                    combined
                }
                return countTopLevelArray(bodyStream, "connections", MAX_CONNECTIONS_STREAM_BYTES)
            }
        } catch (ignored: Exception) {
            return null
        }
    }

    /**
     * Streams a JSON object from [input] and counts the elements of top-level array [targetKey]
     * (treating null or missing key as 0). Returns null if the stream is not a valid JSON object.
     */
    fun countTopLevelArray(input: InputStream, targetKey: String, maxBytes: Int = 32 * 1024 * 1024): Int? {
        val targetBytes = targetKey.toByteArray(StandardCharsets.UTF_8)
        return try {
            JsonArrayCounter(input, maxBytes).count(targetBytes)
        } catch (_: IOException) {
            null
        }
    }

    @Throws(IOException::class)
    private fun sendRequest(socket: Socket, secret: String, path: String, method: String, body: String) {
        val payload = if (body.isEmpty()) ByteArray(0) else body.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString(128 + secret.length + path.length) {
            append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1\r\n")
            if (secret.isNotEmpty()) append("Authorization: Bearer ").append(secret).append("\r\n")
            if (payload.isNotEmpty()) {
                append("Content-Type: application/json\r\nContent-Length: ").append(payload.size).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        val output = socket.getOutputStream()
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (payload.isNotEmpty()) output.write(payload)
        output.flush()
    }

    private fun findHeaderEnd(bytes: ByteArray, from: Int, limit: Int): Int {
        var i = from
        while (i + 3 < limit) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i + 4
            }
            i++
        }
        return -1
    }

    private fun parseStatusCode(bytes: ByteArray, headerEnd: Int): Int {
        var lineEnd = 0
        while (lineEnd < headerEnd && bytes[lineEnd] != '\r'.code.toByte() && bytes[lineEnd] != '\n'.code.toByte()) {
            lineEnd++
        }
        var sp = 0
        while (sp < lineEnd && bytes[sp] != ' '.code.toByte()) sp++
        while (sp < lineEnd && bytes[sp] == ' '.code.toByte()) sp++
        var code = 0
        var digits = 0
        while (sp < lineEnd) {
            val ch = bytes[sp].toInt() and 0xff
            if (ch < '0'.code || ch > '9'.code) break
            code = code * 10 + (ch - '0'.code)
            digits++
            sp++
        }
        return if (digits > 0) code else 0
    }

    private fun isChunkedHeader(bytes: ByteArray, headerEnd: Int): Boolean {
        val header = String(bytes, 0, headerEnd, StandardCharsets.US_ASCII)
        var start = header.indexOf("\r\n")
        if (start < 0) return false
        start += 2
        while (start < header.length) {
            val end = header.indexOf("\r\n", start)
            if (end <= start) break
            val colon = header.indexOf(':', start)
            if (colon in (start + 1)..<end) {
                if (header.regionMatches(start, "Transfer-Encoding", 0, 17, ignoreCase = true)) {
                    val value = header.substring(colon + 1, end)
                    if (value.contains("chunked", ignoreCase = true)) return true
                }
            }
            start = end + 2
        }
        return false
    }

    /** The first complete top-level JSON object in [input], without waiting for the stream to end. */
    @Throws(IOException::class)
    internal fun firstObject(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var depth = 0
        var quoted = false
        var escaped = false
        var read = 0
        while (read < maxBytes) {
            val n = input.read(buf, 0, min(buf.size, maxBytes - read))
            if (n < 0) return null
            read += n
            for (i in 0..<n) {
                val ch = buf[i]
                if (depth == 0) {
                    if (ch != '{'.code.toByte()) continue
                    depth = 1
                    out.write(ch.toInt())
                    continue
                }
                out.write(ch.toInt())
                if (escaped) {
                    escaped = false
                } else if (quoted) {
                    if (ch == '\\'.code.toByte()) escaped = true
                    else if (ch == '"'.code.toByte()) quoted = false
                } else if (ch == '"'.code.toByte()) {
                    quoted = true
                } else if (ch == '{'.code.toByte()) {
                    depth++
                } else if (ch == '}'.code.toByte() && --depth == 0) {
                    return String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            }
        }
        return null
    }

    private class ChunkedStream(input: InputStream) : FilterInputStream(input) {
        private var remaining = 0L
        private var done = false

        @Throws(IOException::class)
        private fun nextChunk(): Boolean {
            if (done) return false
            if (remaining > 0L) return true
            var line = readAsciiLine()
            if (line.isEmpty()) line = readAsciiLine()
            val semi = line.indexOf(';')
            if (semi >= 0) line = line.substring(0, semi)
            remaining = line.trim { it <= ' ' }.toLongOrNull(16) ?: throw IOException("bad chunk size")
            if (remaining == 0L) {
                done = true
                return false
            }
            return true
        }

        @Throws(IOException::class)
        private fun readAsciiLine(): String {
            val sb = StringBuilder(16)
            while (true) {
                val ch = `in`.read()
                if (ch < 0) {
                    if (sb.length == 0) throw IOException("unexpected EOF in chunk")
                    break
                }
                if (ch == '\n'.code) break
                if (ch != '\r'.code) {
                    if (sb.length >= 1024) throw IOException("chunk header too long")
                    sb.append(ch.toChar())
                }
            }
            return sb.toString()
        }

        @Throws(IOException::class)
        override fun read(): Int {
            if (!nextChunk()) return -1
            val b = `in`.read()
            if (b >= 0) remaining--
            return b
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!nextChunk()) return -1
            val n = `in`.read(b, off, min(len.toLong(), remaining).toInt())
            if (n > 0) remaining -= n.toLong()
            return n
        }
    }

    private class JsonArrayCounter(
        private val input: InputStream,
        private val maxBytes: Int
    ) {
        private val buf = ByteArray(8192)
        private var pos = 0
        private var lim = 0
        private var total = 0
        private var peeked = -2

        @Throws(IOException::class)
        private fun readByte(): Int {
            if (peeked != -2) {
                val b = peeked
                peeked = -2
                return b
            }
            if (pos >= lim) {
                val n = input.read(buf)
                if (n <= 0) return -1
                total += n
                if (total > maxBytes) throw IOException("JSON response exceeds maxBytes")
                pos = 0
                lim = n
            }
            return buf[pos++].toInt() and 0xff
        }

        private fun unread(b: Int) {
            peeked = b
        }

        @Throws(IOException::class)
        private fun skipWs(): Int {
            while (true) {
                val b = readByte()
                if (b < 0 || b > 0x20) return b
            }
        }

        @Throws(IOException::class)
        private fun readKeyMatches(target: ByteArray): Boolean {
            var idx = 0
            var matched = true
            while (true) {
                val b = readByte()
                if (b < 0) return false
                if (b == '"'.code) return matched && idx == target.size
                val actual = if (b == '\\'.code) {
                    when (val esc = readByte()) {
                        -1 -> return false
                        '"'.code, '\\'.code, '/'.code -> esc
                        'b'.code -> '\b'.code
                        'f'.code -> 0x0c
                        'n'.code -> '\n'.code
                        'r'.code -> '\r'.code
                        't'.code -> '\t'.code
                        'u'.code -> {
                            var v = 0
                            for (k in 0..3) {
                                val h = readByte()
                                val d = if (h >= 0) Character.digit(h, 16) else -1
                                if (d < 0) return false
                                v = (v shl 4) or d
                            }
                            v
                        }
                        else -> esc
                    }
                } else {
                    b
                }
                if (matched) {
                    if (idx < target.size && (target[idx].toInt() and 0xff) == actual) {
                        idx++
                    } else {
                        matched = false
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun skipValue(firstByte: Int): Boolean {
            when (firstByte) {
                '"'.code -> {
                    while (true) {
                        val b = readByte()
                        if (b < 0) return false
                        if (b == '\\'.code) {
                            if (readByte() < 0) return false
                        } else if (b == '"'.code) {
                            return true
                        }
                    }
                }
                '{'.code, '['.code -> {
                    var depth = 1
                    var inStr = false
                    var esc = false
                    while (depth > 0) {
                        val b = readByte()
                        if (b < 0) return false
                        if (inStr) {
                            if (esc) esc = false
                            else if (b == '\\'.code) esc = true
                            else if (b == '"'.code) inStr = false
                        } else {
                            when (b) {
                                '"'.code -> inStr = true
                                '{'.code, '['.code -> depth++
                                '}'.code, ']'.code -> depth--
                            }
                        }
                    }
                    return true
                }
                '}'.code, ']'.code, ','.code, ':'.code -> return false
                else -> {
                    while (true) {
                        val b = readByte()
                        if (b < 0) return true
                        if (b <= 0x20 || b == ','.code || b == '}'.code || b == ']'.code) {
                            unread(b)
                            return true
                        }
                    }
                }
            }
        }

        @Throws(IOException::class)
        fun count(targetKey: ByteArray): Int? {
            if (skipWs() != '{'.code) return null
            val first = skipWs()
            if (first < 0) return null
            if (first == '}'.code) return 0
            unread(first)

            while (true) {
                if (skipWs() != '"'.code) return null
                val isTarget = readKeyMatches(targetKey)
                if (skipWs() != ':'.code) return null
                val valStart = skipWs()
                if (valStart < 0) return null

                if (isTarget) {
                    if (valStart == 'n'.code) {
                        return if (readByte() == 'u'.code && readByte() == 'l'.code && readByte() == 'l'.code) 0 else null
                    }
                    if (valStart != '['.code) return null
                    var elemStart = skipWs()
                    if (elemStart < 0) return null
                    if (elemStart == ']'.code) return 0
                    var count = 0
                    while (true) {
                        if (!skipValue(elemStart)) return null
                        count++
                        when (skipWs()) {
                            ']'.code -> return count
                            ','.code -> {
                                elemStart = skipWs()
                                if (elemStart < 0 || elemStart == ']'.code) return null
                            }
                            else -> return null
                        }
                    }
                } else {
                    if (!skipValue(valStart)) return null
                    when (skipWs()) {
                        '}'.code -> return 0
                        ','.code -> continue
                        else -> return null
                    }
                }
            }
        }
    }

    internal class Response(val code: Int, val json: JSONObject?)
}
