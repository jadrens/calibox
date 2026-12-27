package dev.calibox.android.app

import dev.calibox.android.CoreApi
import dev.calibox.android.Lang
import dev.calibox.android.R
import org.json.JSONException
import org.json.JSONObject
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.min

/**
 * Minimal HTTP/1.1 client for the calibox-core external controller. HttpURLConnection cannot send
 * PATCH, which /configs needs, so requests go over a plain socket like StatusService.
 */
internal class Controller(val host: String, val port: Int, secret: String?) {
    internal class Result(val code: Int, val body: String) {
        fun ok(): Boolean {
            return code >= 200 && code < 300
        }

        @Throws(IOException::class)
        fun json(): JSONObject {
            try {
                return JSONObject(body)
            } catch (e: JSONException) {
                throw IOException(Lang.text(R.string.err_not_json, e.message), e)
            }
        }

        /** The core answers failures with {"message": "..."}.  */
        fun error(): String {
            try {
                val message = JSONObject(body).optString("message", "")
                if (!message.isEmpty()) return message
            } catch (ignored: JSONException) {
            }
            return if (body.isEmpty()) "HTTP " + code else "HTTP " + code + " " + body.trim { it <= ' ' }
        }
    }

    internal fun interface LineHandler {
        fun onLine(line: String?)
    }

    val secret: String

    init {
        this.secret = if (secret == null) "" else secret
    }

    fun describe(): String {
        return host + ":" + port
    }

    @Throws(IOException::class)
    fun get(path: String): Result {
        return call("GET", path, null, 10000)
    }

    @Throws(IOException::class)
    fun json(path: String): JSONObject {
        val result = get(path)
        if (!result.ok()) throw IOException(result.error())
        return result.json()
    }

    /** Counts active connections from GET /connections without building a full JSONObject tree. */
    @Throws(IOException::class)
    fun countConnections(): Int {
        open(10000).use { socket ->
            val response = request(socket, "GET", "/connections", null)
            if (response.code < 200 || response.code >= 300) {
                throw IOException("HTTP " + response.code)
            }
            return CoreApi.countTopLevelArray(response.body, "connections")
                ?: throw IOException(Lang.text(R.string.err_not_json, "/connections"))
        }
    }

    /** Sends a request and throws with the core's own message when it is rejected.  */
    @Throws(IOException::class)
    fun send(method: String, path: String, body: String?): Result {
        val result = call(method, path, body, 30000)
        if (!result.ok()) throw IOException(result.error())
        return result
    }

    @Throws(IOException::class)
    fun call(method: String, path: String?, body: String?, timeoutMs: Int): Result {
        open(timeoutMs).use { socket ->
            val response = request(socket, method, path, body)
            val input = response.body
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            var count: Int
            while ((input.read(buffer).also { count = it }) != -1) {
                if (bytes.size() + count > BODY_LIMIT) throw IOException(Lang.text(R.string.err_response_large))
                bytes.write(buffer, 0, count)
            }
            return Result(response.code, String(bytes.toByteArray(), StandardCharsets.UTF_8))
        }
    }

    /**
     * Streams a long-lived endpoint such as /traffic or /logs line by line on the calling thread.
     * Closing the returned handle from another thread ends the stream.
     */
    fun stream(path: String, readTimeoutMs: Int, handler: LineHandler, onEnd: Runnable?): Closeable {
        val holder = arrayOfNulls<Socket>(1)
        val closed = BooleanArray(1)
        val thread = Thread(Runnable {
            try {
                open(readTimeoutMs).use { socket ->
                    synchronized(holder) {
                        if (closed[0]) return@Runnable
                        holder[0] = socket
                    }
                    val response = request(socket, "GET", path, null)
                    if (response.code != 200) throw IOException("HTTP " + response.code)
                    val input = response.body
                    val reader = BufferedReader(
                        InputStreamReader(input, StandardCharsets.UTF_8)
                    )
                    var line: String?
                    while ((reader.readLine().also { line = it }) != null) {
                        if (!line!!.isEmpty()) handler.onLine(line)
                    }
                }
            } catch (ignored: IOException) {
            } finally {
                val wasClosed: Boolean
                synchronized(holder) {
                    wasClosed = closed[0]
                }
                if (!wasClosed && onEnd != null) onEnd.run()
            }
        }, "calibox-stream" + path)
        thread.setDaemon(true)
        thread.start()
        return Closeable {
            val socket: Socket?
            synchronized(holder) {
                closed[0] = true
                socket = holder[0]
            }
            if (socket != null) socket.close()
            thread.interrupt()
        }
    }

    @Throws(IOException::class)
    private fun open(timeoutMs: Int): Socket {
        if (secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0) throw IOException(Lang.text(R.string.err_secret_newline))
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), 2000)
            socket.setSoTimeout(timeoutMs)
            return socket
        } catch (e: IOException) {
            socket.close()
            throw IOException(Lang.text(R.string.err_connect, describe()), e)
        }
    }

    private class Response(val code: Int, val body: InputStream)

    @Throws(IOException::class)
    private fun request(
        socket: Socket, method: String, path: String?,
        body: String?
    ): Response {
        val payload = if (body == null) ByteArray(0) else body.toByteArray(StandardCharsets.UTF_8)
        val head = StringBuilder()
            .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            .append("Host: ").append(host).append(':').append(port).append("\r\n")
            .append("Connection: close\r\n")
        if (!secret.isEmpty()) head.append("Authorization: Bearer ").append(secret).append("\r\n")
        if (body != null) head.append("Content-Type: application/json\r\nContent-Length: ")
            .append(payload.size).append("\r\n")
        head.append("\r\n")
        val output = socket.getOutputStream()
        output.write(head.toString().toByteArray(StandardCharsets.UTF_8))
        output.write(payload)
        output.flush()

        val input: InputStream = BufferedInputStream(socket.getInputStream())
        val status: String = readLine(input)
        val sp1 = status.indexOf(' ')
        if (sp1 <= 0 || !status.startsWith("HTTP/")) throw IOException(Lang.text(R.string.err_http_response))
        var codeStart = sp1 + 1
        while (codeStart < status.length && status[codeStart] == ' ') codeStart++
        if (codeStart >= status.length) throw IOException(Lang.text(R.string.err_http_response))
        val sp2 = status.indexOf(' ', codeStart)
        val codeToken = if (sp2 < 0) status.substring(codeStart) else status.substring(codeStart, sp2)
        val code: Int
        try {
            code = codeToken.toInt()
        } catch (e: NumberFormatException) {
            throw IOException(Lang.text(R.string.err_http_status), e)
        }
        var length: Long = -1
        var chunked = false
        var line: String
        while (!(readLine(input).also { line = it }).isEmpty()) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val name = line.substring(0, colon).trim { it <= ' ' }.lowercase()
            val value = line.substring(colon + 1).trim { it <= ' ' }
            if (name == "content-length") {
                try {
                    length = value.toLong()
                } catch (ignored: NumberFormatException) {
                }
            } else if (name == "transfer-encoding") {
                chunked = value.lowercase().contains("chunked")
            }
        }
        if (code == 204 || code == 304 || method == "HEAD") return Response(code, ByteArrayInputStream(ByteArray(0)))
        if (chunked) return Response(code, ChunkedInput(input))
        if (length >= 0) return Response(code, LimitedInput(input, length))
        return Response(code, input)
    }

    private class LimitedInput(`in`: InputStream, private var remaining: Long) : FilterInputStream(`in`) {
        @Throws(IOException::class)
        override fun available(): Int {
            return min(remaining, `in`.available().toLong()).toInt()
        }

        @Throws(IOException::class)
        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = `in`.read()
            if (value >= 0) remaining--
            return value
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray?, offset: Int, count: Int): Int {
            if (remaining <= 0) return -1
            val value = `in`.read(buffer, offset, min(count.toLong(), remaining).toInt())
            if (value > 0) remaining -= value.toLong()
            return value
        }
    }

    private class ChunkedInput(`in`: InputStream) : FilterInputStream(`in`) {
        private var remaining: Long = 0
        private var done = false

        @Throws(IOException::class)
        fun nextChunk(): Boolean {
            if (done) return false
            if (remaining > 0) return true
            var size: String = readLine(`in`)
            if (size.isEmpty()) size = readLine(`in`)
            val extension = size.indexOf(';')
            if (extension >= 0) size = size.substring(0, extension)
            try {
                remaining = size.trim { it <= ' ' }.toLong(16)
            } catch (e: NumberFormatException) {
                throw IOException(Lang.text(R.string.err_http_chunk), e)
            }
            if (remaining == 0L) {
                done = true
                return false
            }
            return true
        }

        // Only bytes of the current chunk count; the raw stream also holds chunk framing, which
        // would make InputStreamReader block for the next chunk instead of returning a line.
        @Throws(IOException::class)
        override fun available(): Int {
            return if (done) 0 else min(remaining, `in`.available().toLong()).toInt()
        }

        @Throws(IOException::class)
        override fun read(): Int {
            if (!nextChunk()) return -1
            val value = `in`.read()
            if (value >= 0) remaining--
            return value
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray?, offset: Int, count: Int): Int {
            if (!nextChunk()) return -1
            val value = `in`.read(buffer, offset, min(count.toLong(), remaining).toInt())
            if (value > 0) remaining -= value.toLong()
            return value
        }
    }

    companion object {
        private val BODY_LIMIT = 32 * 1024 * 1024

        fun encode(value: String): String? {
            try {
                return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
            } catch (e: IOException) {
                throw IllegalStateException(e)
            }
        }

        @Throws(IOException::class)
        private fun readLine(input: InputStream): String {
            val line = ByteArrayOutputStream()
            var ch: Int
            while ((input.read().also { ch = it }) != -1) {
                if (ch == '\n'.code) break
                if (ch != '\r'.code) line.write(ch)
                if (line.size() > 16384) throw IOException(Lang.text(R.string.err_http_header))
            }
            if (ch == -1 && line.size() == 0) throw IOException(Lang.text(R.string.err_http_closed))
            return String(line.toByteArray(), StandardCharsets.ISO_8859_1)
        }
    }
}
