package dev.mihomod.bridge

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

internal object MihomoApi {
    fun request(port: Int, secret: String, path: String, method: String, body: String): Response {
        if (port < 1 || port > 65535 || secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0) return Response(0, null)
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 1000)
                socket.setSoTimeout(1500)
                val payload = body.toByteArray(StandardCharsets.UTF_8)
                val headers = (method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                        + (if (secret.isEmpty()) "" else "Authorization: Bearer " + secret + "\r\n")
                        + (if (payload.size == 0) "" else ("Content-Type: application/json\r\nContent-Length: "
                        + payload.size + "\r\n"))
                        + "Connection: close\r\n\r\n")
                val output = socket.getOutputStream()
                output.write(headers.toByteArray(StandardCharsets.UTF_8))
                output.write(payload)
                output.flush()

                val input = socket.getInputStream()
                val received = ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                var headerEnd = -1
                var code = 0
                var objectStart = -1
                var depth = 0
                var quoted = false
                var escaped = false
                var scanned = 0
                while (received.size() < 4 * 1024 * 1024) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    received.write(chunk, 0, count)
                    val bytes = received.toByteArray()
                    if (headerEnd < 0) {
                        var i = 0
                        while (i + 3 < bytes.size) {
                            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() && bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()) {
                                headerEnd = i + 4
                                break
                            }
                            i++
                        }
                        if (headerEnd < 0) continue
                        val status = String(bytes, 0, headerEnd, StandardCharsets.US_ASCII)
                        val parts: Array<String?> = status.split(" ".toRegex(), limit = 3).toTypedArray()
                        if (parts.size >= 2) code = parts[1]!!.toInt()
                        if (code == 204 || code >= 400) return Response(code, null)
                        scanned = headerEnd
                    }
                    for (i in scanned..<bytes.size) {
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
                            val json = String(
                                bytes, objectStart, i + 1 - objectStart,
                                StandardCharsets.UTF_8
                            )
                            return Response(code, JSONObject(json))
                        }
                    }
                    scanned = bytes.size
                }
                return Response(code, null)
            }
        } catch (ignored: Exception) {
            return Response(0, null)
        }
    }

    internal class Response(val code: Int, val json: JSONObject?)
}
