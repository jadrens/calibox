package dev.calibox.android.app

import dev.calibox.android.ControllerParser
import dev.calibox.android.CoreApi
import dev.calibox.android.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.DayOfWeek
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Extended JVM regression suite covering HistoryMath, Stun RFC 5389 binary protocol,
 * CaptureFormat (pretty body, hex dump, shell-safe cURL, HAR 1.2, wildcard hosts),
 * CoreApi streaming JSON scanner, Controller HTTP/chunked/stream client, Brands, and Root.
 */
object ExtendedRegressionTests {
    private fun check(condition: Boolean, message: String) {
        RegressionTests.check(condition, message)
    }

    @Throws(Exception::class)
    fun runAll() {
        historyMath()
        stunProtocolAndUdpProbe()
        captureFormattingAndHar()
        coreApiAndControllerHttp()
        brandsAndRootQuoting()
        streamingParsersAndPerformanceRegressions()
        dev.calibox.android.VpnLifecycleRegressionTests.runAll()
        powerOptimizations()
    }

    private fun historyMath() {
        check(HistoryMath.stepFor(1) == "5m", "1d uses 5m step")
        check(HistoryMath.stepFor(7) == "1h", "7d uses 1h step")
        check(HistoryMath.stepFor(30) == "1d", "30d uses 1d step")
        check(HistoryMath.seconds("5m") == 300L && HistoryMath.seconds("1h") == 3600L && HistoryMath.seconds("1d") == 86400L, "step seconds")

        val feb2026 = HistoryMath.calendarDays(YearMonth.of(2026, 2))
        check(feb2026.first().dayOfWeek == DayOfWeek.MONDAY, "calendar starts on Monday")
        check(feb2026.last().dayOfWeek == DayOfWeek.SUNDAY, "calendar ends on Sunday")
        check(feb2026.size % 7 == 0, "calendar grid has full weeks")

        check(HistoryMath.heatLevel(0, 100) == 0 && HistoryMath.heatLevel(50, 0) == 0, "zero heat level")
        check(HistoryMath.heatLevel(1, 1000) == 1 && HistoryMath.heatLevel(1000, 1000) == 5, "heat level bounds")
        check(HistoryMath.niceMax(0) == 1024L && HistoryMath.niceMax(1500) == 2048L, "niceMax rounding")

        val z = ZoneOffset.UTC
        val from = OffsetDateTime.of(2026, 6, 1, 0, 0, 0, 0, z)
        val to = OffsetDateTime.of(2026, 6, 1, 4, 0, 0, 0, z)
        val first = OffsetDateTime.of(2026, 6, 1, 1, 0, 0, 0, z)
        val now = Instant.parse("2026-06-01T03:00:00Z")
        val p2 = HistoryMath.Point(OffsetDateTime.of(2026, 6, 1, 2, 0, 0, 0, z), 100, 200, 3)

        check(HistoryMath.fill(listOf(p2), "1h", from, to, null, now).isEmpty(), "null first returns empty")
        val filledHourly = HistoryMath.fill(listOf(p2), "1h", from, to, first, now)
        check(filledHourly.size == 2, "hourly fill clipped to [max(from,first), min(to,now))")
        check(filledHourly[0].total == 0L && filledHourly[1].total == 300L, "hourly zero-fill and preserved point")

        val dayFrom = OffsetDateTime.of(2026, 6, 1, 0, 0, 0, 0, z)
        val dayTo = OffsetDateTime.of(2026, 6, 4, 0, 0, 0, 0, z)
        val dayPoint = HistoryMath.Point(OffsetDateTime.of(2026, 6, 2, 0, 0, 0, 0, z), 10, 20, 1)
        val filledDays = HistoryMath.fill(listOf(dayPoint), "1d", dayFrom, dayTo, dayFrom, Instant.parse("2026-06-05T00:00:00Z"))
        check(filledDays.map { it.total } == listOf(0L, 30L, 0L), "daily zero-fill")
        println("  history math: steps, calendar weeks, heat levels, and gap zero-filling")
    }

    @Throws(Exception::class)
    private fun stunProtocolAndUdpProbe() {
        check(Stun.parseServer(null).host == "stun.l.google.com", "empty server defaults to Google")
        check(Stun.parseServer("cloudflare").port == 3478, "named server lookup")
        val v6 = Stun.parseServer("stun://[2001:db8::1]:19305")
        check(v6.host == "2001:db8::1" && v6.port == 19305, "IPv6 STUN URI")
        val badPort = Stun.parseServer("stun.example.com:99999")
        check(badPort.host == "stun.example.com" && badPort.port == 3478, "invalid STUN port falls back to 3478")

        val magic = 0x2112A442
        val txId = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val rawIp4 = byteArrayOf(203.toByte(), 0, 113, 42)
        val port = 54321
        val xorPort = port xor (magic ushr 16)
        val key = ByteBuffer.allocate(16).putInt(magic).put(txId).array()
        val xorIp4 = ByteArray(4) { i -> (rawIp4[i].toInt() xor key[i].toInt()).toByte() }

        val pkt4 = ByteBuffer.allocate(32)
            .putShort(0x0101.toShort())
            .putShort(12.toShort())
            .putInt(magic)
            .put(txId)
            .putShort(0x0020.toShort()) // XOR-MAPPED-ADDRESS
            .putShort(8.toShort())
            .put(0.toByte())
            .put(1.toByte()) // IPv4
            .putShort(xorPort.toShort())
            .put(xorIp4)
            .array()

        val parsed4 = Stun.parse(pkt4, pkt4.size, txId)
        check(parsed4 != null && parsed4.port == 54321 && parsed4.address.hostAddress == "203.0.113.42", "RFC 5389 IPv4 XOR-MAPPED-ADDRESS")
        check(Stun.parse(pkt4, pkt4.size, ByteArray(12)) == null, "mismatched transaction ID rejected")
        check(Stun.parse(pkt4, 12, txId) == null, "truncated STUN header rejected")

        // IPv6 XOR-MAPPED-ADDRESS
        val rawIp6 = InetAddress.getByName("2001:db8::abcd").address
        val xorIp6 = ByteArray(16) { i -> (rawIp6[i].toInt() xor key[i].toInt()).toByte() }
        val pkt6 = ByteBuffer.allocate(44)
            .putShort(0x0101.toShort())
            .putShort(24.toShort())
            .putInt(magic)
            .put(txId)
            .putShort(0x0020.toShort())
            .putShort(20.toShort())
            .put(0.toByte())
            .put(2.toByte()) // IPv6
            .putShort(xorPort.toShort())
            .put(xorIp6)
            .array()
        val parsed6 = Stun.parse(pkt6, pkt6.size, txId)
        check(parsed6 != null && parsed6.port == 54321 && parsed6.address == InetAddress.getByAddress(rawIp6), "RFC 5389 IPv6 XOR-MAPPED-ADDRESS")

        // Live UDP round-trip against ephemeral local STUN responder
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            val responder = Thread {
                try {
                    val reqBuf = ByteArray(64)
                    val reqPkt = DatagramPacket(reqBuf, reqBuf.size)
                    server.soTimeout = 2000
                    server.receive(reqPkt)
                    val reqTx = reqBuf.copyOfRange(8, 20)
                    val respKey = ByteBuffer.allocate(16).putInt(magic).put(reqTx).array()
                    val xPort = reqPkt.port xor (magic ushr 16)
                    val addrBytes = byteArrayOf(198.toByte(), 51, 100, 7)
                    val xAddr = ByteArray(4) { i -> (addrBytes[i].toInt() xor respKey[i].toInt()).toByte() }
                    val resp = ByteBuffer.allocate(32)
                        .putShort(0x0101.toShort())
                        .putShort(12.toShort())
                        .putInt(magic)
                        .put(reqTx)
                        .putShort(0x0020.toShort())
                        .putShort(8.toShort())
                        .put(0.toByte())
                        .put(1.toByte())
                        .putShort(xPort.toShort())
                        .put(xAddr)
                        .array()
                    server.send(DatagramPacket(resp, resp.size, reqPkt.address, reqPkt.port))
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            val res = Stun.probe(Stun.Server("Local", "127.0.0.1", server.localPort))
            responder.join(2000)
            check(res.error == null && res.mapped?.address?.hostAddress == "198.51.100.7", "live UDP STUN probe round-trip")
        }
        println("  STUN: URI parsing, IPv4/IPv6 XOR-MAPPED-ADDRESS codec, and live UDP probe")
    }

    private fun captureFormattingAndHar() {
        val rawBytes = byteArrayOf(0x00, 0x01, 0x02, 0x7f, 0x41)
        val b64Bin = Base64.getEncoder().encodeToString(rawBytes)
        check(CaptureFormat.decodeBodyBytes(b64Bin, "base64").contentEquals(rawBytes), "base64 body decode")
        check(CaptureFormat.decodeBodyBytes("abc", "none").isEmpty(), "none encoding returns empty")
        check(CaptureFormat.prettyBody(b64Bin, "base64", "application/octet-stream") == "[Binary payload · 5 B]", "binary payload summary")

        val prettyJson = CaptureFormat.prettyBody("{\"a\":1,\"b\":[true]}", "utf8", "application/json")
        check(prettyJson.contains("\n  \"a\": 1"), "JSON pretty printing")

        val prettyForm = CaptureFormat.prettyBody("user=alice%20smith&role=admin", "utf8", "application/x-www-form-urlencoded")
        check(prettyForm == "user = alice smith\nrole = admin", "form-urlencoded pretty printing")

        val dump = CaptureFormat.hexDump("Hello Calibox 0123456789".toByteArray(StandardCharsets.UTF_8), maxBytes = 16)
        check(dump.startsWith("00000000  48 65 6c 6c 6f 20 43 61  6c 69 62 6f 78 20 30 31  |Hello Calibox 01|"), "Wireshark 16-byte hex dump")
        check(dump.contains("(+8 bytes truncated)"), "hex dump truncation footer")

        val headers = JSONArray()
            .put(JSONArray().put("Content-Type").put("application/json"))
            .put(JSONArray().put("Content-Length").put("15"))
            .put(JSONArray().put("X-Token").put("a'b"))
        check(CaptureFormat.headerValue(headers, "x-token") == "a'b", "case-insensitive header lookup")
        check(CaptureFormat.formatHeaders(headers, "token") == "X-Token: a'b", "header keyword filter")

        val detail = JSONObject()
            .put("method", "POST")
            .put("scheme", "https")
            .put("host", "api.example.com")
            .put("url", "v1/echo?x=1")
            .put("status", 201)
            .put("duration_ms", 42)
            .put("request_headers", headers)
            .put("request_body", "{\"msg\":\"it's\"}")
            .put("request_body_encoding", "utf8")
            .put("request_size", 14)
            .put("response_headers", JSONArray().put(JSONArray().put("Content-Type").put("application/octet-stream")))
            .put("response_body", b64Bin)
            .put("response_body_encoding", "base64")
            .put("response_size", 5)

        val curl = CaptureFormat.toCurl(detail)
        check(curl.contains("-X 'POST' 'https://api.example.com/v1/echo?x=1'"), "cURL method and URL")
        check(!curl.contains("Content-Length"), "cURL omits Content-Length")
        check(curl.contains("'X-Token: a'\\''b'"), "cURL escapes embedded single quotes")
        check(curl.contains("--data-raw '{\"msg\":\"it'\\''s\"}'"), "cURL escapes request body")

        val har = JSONObject(CaptureFormat.toHar(listOf(detail)))
        val log = har.getJSONObject("log")
        check(log.getString("version") == "1.2", "HAR 1.2 version")
        val entry = log.getJSONArray("entries").optJSONObject(0)!!
        check(entry.getJSONObject("response").getInt("status") == 201, "HAR response status")
        check(entry.getJSONObject("response").getString("statusText") == "Created", "HAR statusText")
        check(entry.getJSONObject("response").getJSONObject("content").getString("encoding") == "base64", "HAR base64 response encoding")

        check(CaptureFormat.cleanHost("API.Example.com:8443") == "api.example.com", "cleanHost strips port")
        check(CaptureFormat.cleanHost("[2001:db8::1]:443") == "2001:db8::1", "cleanHost unwraps bracketed IPv6")
        check(CaptureFormat.parentWildcard("a.b.example.com") == "*.b.example.com", "3+ label parent wildcard")
        check(CaptureFormat.parentWildcard("example.com") == "*.example.com", "2-label wildcard")
        check(CaptureFormat.parentWildcard("1.1.1.1") == null && CaptureFormat.parentWildcard("2001:db8::1") == null, "IP literals have no wildcard")
        println("  capture format: body decoder, hex dump, shell-safe cURL, HAR 1.2, and host wildcards")
    }

    @Throws(Exception::class)
    private fun coreApiAndControllerHttp() {
        // Header injection guard on secret & port bounds
        check(CoreApi.request(0, "", "/version", "GET", "").code == 0, "CoreApi rejects port 0")
        check(CoreApi.request(9090, "bad\r\nInjected: 1", "/version", "GET", "").code == 0, "CoreApi rejects CRLF secret")
        check(Controller.encode("HK 01/Auto+Relay") == "HK%2001%2FAuto%2BRelay", "Controller URL segment encoding")

        var rejectedCrlf = false
        try {
            Controller("127.0.0.1", 9, "bad\nsecret").get("/version")
        } catch (_: IOException) {
            rejectedCrlf = true
        }
        check(rejectedCrlf, "Controller rejects newline in secret")

        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = Thread {
                try {
                    // 1. CoreApi GET with nested braces and escaped quotes inside JSON string
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val body = """{"mode":"rule","note":"quote \" and } brace","tun":{"enable":true}}"""
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n$body"
                        s.getOutputStream().write(resp.toByteArray(StandardCharsets.UTF_8))
                    }
                    // 2. Controller chunked response with chunk extension (;ext=val)
                    server.accept().use { s ->
                        val reqBytes = ByteArray(1024)
                        val n = s.getInputStream().read(reqBytes)
                        val reqStr = String(reqBytes, 0, n, StandardCharsets.UTF_8)
                        val authOk = reqStr.contains("Authorization: Bearer s3cr3t")
                        val chunk1 = """{"ok":$authOk,"""
                        val chunk2 = """"version":"1.2.3"}"""
                        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                            Integer.toHexString(chunk1.length) + ";ext=1\r\n" + chunk1 + "\r\n" +
                            Integer.toHexString(chunk2.length) + "\r\n" + chunk2 + "\r\n" +
                            "0\r\n\r\n"
                        s.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
                    }
                    // 3. Controller 400 error surfacing {"message":"bad rule"}
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val errBody = """{"message":"invalid route rule"}"""
                        val raw = "HTTP/1.1 400 Bad Request\r\nContent-Length: ${errBody.length}\r\n\r\n$errBody"
                        s.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
                    }
                    // 4. Controller live line stream (/traffic)
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n".toByteArray())
                        out.write("{\"up\":10,\"down\":20}\n{\"up\":30,\"down\":40}\n".toByteArray())
                        out.flush()
                        Thread.sleep(500)
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            val apiRes = CoreApi.request(port, "s3cr3t", "/configs", "GET", "")
            check(apiRes.code == 200 && apiRes.json?.getJSONObject("tun")?.getBoolean("enable") == true, "CoreApi parses nested JSON with quoted braces")

            val ctrl = Controller("127.0.0.1", port, "s3cr3t")
            val verJson = ctrl.json("/version")
            check(verJson.getBoolean("ok") && verJson.getString("version") == "1.2.3", "Controller decodes chunked body and sends Bearer token")

            var errMsg = ""
            try {
                ctrl.send("PATCH", "/configs", "{\"mode\":\"bad\"}")
            } catch (e: IOException) {
                errMsg = e.message ?: ""
            }
            check(errMsg == "invalid route rule", "Controller extracts core JSON error message")

            val lines = CopyOnWriteArrayList<String>()
            val gotTwo = CountDownLatch(2)
            val handle = ctrl.stream("/traffic", 3000, { line ->
                if (line != null) {
                    lines.add(line)
                    gotTwo.countDown()
                }
            }, null)
            check(gotTwo.await(3, TimeUnit.SECONDS), "Controller stream delivered lines")
            handle.close()
            check(lines.size == 2 && JSONObject(lines[1]).getInt("down") == 40, "Controller stream payload integrity")

            worker.join(2000)
        }
        println("  HTTP clients: CoreApi streaming scanner and Controller chunked/error/stream transport")
    }

    private fun brandsAndRootQuoting() {
        check(Brands.icon("OpenAI Auto") == R.drawable.ic_brand_openai, "OpenAI substring match")
        check(Brands.icon("US GPT Pool") == R.drawable.ic_brand_openai, "whole-word =gpt match")
        check(Brands.icon("Meta AI") == R.drawable.ic_brand_meta, "whole-word =meta match")
        check(Brands.icon("metadata-relay") == 0, "=meta does not match metadata substring")
        check(Brands.icon("X / Twitter") == R.drawable.ic_brand_x, "whole-word =x match")
        check(Brands.icon("xray-direct") == 0, "=x does not match xray substring")
        check(Brands.icon("谷歌服务") == R.drawable.ic_brand_google, "CJK brand match")

        check(Brands.geosite("geolocation-!cn") == 0, "negated !cn geosite does not match CN flag")
        check(Brands.geosite("cn") == R.drawable.ic_brand_flag_cn, "plain cn geosite matches CN flag")
        check(Brands.geosite("openai@cn") == R.drawable.ic_brand_openai, "geosite @attr stripped before matching")

        check(Root.quote("/data/adb/calibox") == "'/data/adb/calibox'", "Root.quote simple path")
        check(Root.quote("a'b") == "'a'\\''b'", "Root.quote escapes single quotes safely")
        println("  brands & root: word-boundary matching, GeoSite negation stripping, and shell quoting")
    }

    @Throws(Exception::class)
    private fun streamingParsersAndPerformanceRegressions() {
        // 1. CoreApi.countTopLevelArray streaming counter across edge cases
        val countJson = { raw: String ->
            CoreApi.countTopLevelArray(ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8)), "connections")
        }
        check(countJson("""{"downloadTotal":10,"connections":null,"uploadTotal":20}""") == 0, "null connections counts as 0")
        check(countJson("""{"connections":[]}""") == 0, "empty connections array counts as 0")
        check(countJson("""{"downloadTotal":10,"uploadTotal":20}""") == 0, "missing connections key counts as 0")
        check(
            countJson(
                """{"meta":{"connections":[1,2,3,4]},"connections":[""" +
                    """{"id":"c1","chains":["GLOBAL","US-01"],"metadata":{"note":"quote \" ] } inside string"}},""" +
                    """{"id":"c2","chains":["DIRECT"],"metadata":{"nested":{"arr":[10,20]}}},""" +
                    """{"id":"c3","chains":[]}],"uploadTotal":99}"""
            ) == 3,
            "nested connections key ignored and top-level connections array with nested structures/quotes counted accurately"
        )
        check(countJson("not-json") == null, "malformed stream returns null")

        // 2. CoreApi multi-chunk large payload + chunked response + live countConnections / Controller.countConnections
        val largeBuilder = StringBuilder(96 * 1024)
        largeBuilder.append("""{"uploadTotal":123,"connections":[""")
        for (i in 0 until 250) {
            if (i > 0) largeBuilder.append(',')
            largeBuilder.append("""{"id":"conn-$i","chains":["Proxy","HK-Node-$i"],"rulePayload":"domain-$i.example.com"}""")
        }
        largeBuilder.append("""],"downloadTotal":456}""")
        val largePayload = largeBuilder.toString()

        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = Thread {
                try {
                    // Request 1: CoreApi.request with >64 KB JSON written in 1 KB chunks
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                        val raw = largePayload.toByteArray(StandardCharsets.UTF_8)
                        var off = 0
                        while (off < raw.size) {
                            val n = minOf(1024, raw.size - off)
                            out.write(raw, off, n)
                            out.flush()
                            off += n
                        }
                    }
                    // Request 2: CoreApi.request with Transfer-Encoding: chunked
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val p1 = """{"mode":"rule","""
                        val p2 = """"tun":{"enable":true,"device":"tun0"}}"""
                        val raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                            Integer.toHexString(p1.length) + "\r\n" + p1 + "\r\n" +
                            Integer.toHexString(p2.length) + "\r\n" + p2 + "\r\n0\r\n\r\n"
                        s.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
                    }
                    // Request 3: CoreApi.countConnections over chunked HTTP stream
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val bytes = largePayload.toByteArray(StandardCharsets.UTF_8)
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                        var off = 0
                        while (off < bytes.size) {
                            val n = minOf(2048, bytes.size - off)
                            out.write((Integer.toHexString(n) + "\r\n").toByteArray(StandardCharsets.UTF_8))
                            out.write(bytes, off, n)
                            out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
                            off += n
                        }
                        out.write("0\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                    // Request 4: Controller.countConnections
                    server.accept().use { s ->
                        s.getInputStream().read(ByteArray(1024))
                        val raw = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n$largePayload"
                        s.getOutputStream().write(raw.toByteArray(StandardCharsets.UTF_8))
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            val bigRes = CoreApi.request(port, "tok", "/connections", "GET", "")
            check(
                bigRes.code == 200 && bigRes.json?.optJSONArray("connections")?.length() == 250,
                "CoreApi.request parses multi-chunk >64KB JSON accurately"
            )
            val chunkedRes = CoreApi.request(port, "tok", "/configs", "GET", "")
            check(
                chunkedRes.code == 200 && chunkedRes.json?.optJSONObject("tun")?.optString("device") == "tun0",
                "CoreApi.request decodes Transfer-Encoding: chunked body"
            )
            check(CoreApi.countConnections(port, "tok") == 250, "CoreApi.countConnections counts chunked /connections in constant memory")
            val ctrl = Controller("127.0.0.1", port, "tok")
            check(ctrl.countConnections() == 250, "Controller.countConnections counts 250 active connections")
            worker.join(2000)
        }

        // 3. ControllerParser.parse(File) streaming & ControllerParser.tail reverse scan
        val tempYaml = File.createTempFile("calibox-ctrl-stream-", ".yaml")
        try {
            val sb = StringBuilder()
            sb.append("proxies:\n")
            for (i in 0 until 1500) {
                sb.append("  - { name: 'Node-$i', type: ss, server: 192.0.2.1, port: 443 }\n")
            }
            sb.append("external-controller: 127.0.0.1:9090\n")
            sb.append("secret: old-secret\n")
            sb.append("api:\n  enable: true\n  listen: 127.0.0.1:29090\n  secret: 'stream-secret'\n")
            tempYaml.writeText(sb.toString(), StandardCharsets.UTF_8)
            val fromFile = ControllerParser.parse(tempYaml)
            val fromText = ControllerParser.parse(sb.toString())
            check(fromFile == fromText && fromFile.port == 29090 && fromFile.secret == "stream-secret", "ControllerParser.parse(File) matches parse(String)")
        } finally {
            tempYaml.delete()
        }

        check(ControllerParser.tail("", 10) == "", "tail empty string")
        check(ControllerParser.tail("  \n\r\n  ", 10) == "", "tail whitespace-only string")
        check(ControllerParser.tail("line1\nline2\nline3\n", 2) == "line2\nline3", "tail last 2 lines")
        check(ControllerParser.tail("only1\nonly2", 5) == "only1\nonly2", "tail more lines than input")

        // 4. QueryFilter allocation-free matches(fieldLookup, anyFieldMatches) parity with matches(Map)
        val mapFields = mapOf(
            "host" to "api.OpenAI.com:443",
            "process" to "com.telegram.messenger",
            "node" to "HK-IPLC-01",
            "rule" to "GEOSITE(openai)",
            "network" to "TCP"
        )
        val queries = listOf(
            "",
            "openai",
            "host:openai.com -network:udp",
            "process:Telegram node:hk",
            "http:8080",
            "-host:google.com rule:geosite"
        )
        for (rawQ in queries) {
            val qf = QueryFilter.parse(rawQ)
            val viaMap = qf.matches(mapFields)
            val viaLambda = qf.matches(
                { field -> mapFields[field] },
                { needle -> mapFields.values.any { it.contains(needle, ignoreCase = true) } }
            )
            check(viaMap == viaLambda, "QueryFilter lambda overload matches map overload for '$rawQ'")
        }

        // 5. PendingLogs.clear() resets scheduled flag so subsequent offer() reschedules flush
        val pending = PendingLogs<String>(8)
        check(pending.offer("first"), "initial offer schedules flush")
        check(!pending.offer("second"), "second offer while scheduled returns false")
        pending.clear()
        check(pending.offer("after-clear"), "offer after clear() must return true to schedule a new flush")
        check(pending.drain(false) == listOf("after-clear"), "drain returns post-clear entry")

        // 6. Brands bounded cache consistency across repeat lookups
        check(Brands.icon("US GPT Pool") == R.drawable.ic_brand_openai && Brands.icon("US GPT Pool") == R.drawable.ic_brand_openai, "Brands.icon cache repeat lookup")
        check(Brands.geosite("geolocation-!cn") == 0 && Brands.geosite("geolocation-!cn") == 0, "Brands.geosite cache repeat lookup")
        println("  streaming & perf regressions: CoreApi array counter, chunked client, File YAML parser, QueryFilter, PendingLogs")
    }

    private fun powerOptimizations() {
        // 1. TrafficChart animation gating & shortened glide duration
        check(PowerLogic.TRAFFIC_GLIDE_MS in 100L..400L, "TrafficChart glide duration shortened well below 900ms")
        val flatDown = longArrayOf(0L, 0L, 0L, 0L)
        val flatUp = longArrayOf(0L, 0L, 0L, 0L)
        check(!PowerLogic.shouldAnimateTraffic(flatDown, flatUp, 4, 0L, 0L), "unchanged all-zero traffic does not animate")
        check(PowerLogic.shouldAnimateTraffic(flatDown, flatUp, 4, 1024L, 0L), "new non-zero traffic triggers animation")
        val constantDown = longArrayOf(500L, 500L, 500L)
        val constantUp = longArrayOf(200L, 200L, 200L)
        check(!PowerLogic.shouldAnimateTraffic(constantDown, constantUp, 3, 500L, 200L), "flat constant traffic skips animation")
        check(!PowerLogic.shouldAnimateTraffic(constantDown, constantUp, 0, 1L, 1L), "empty series does not animate")

        // 2. HoursHeatmap flat index mapping
        check(PowerLogic.heatmapCellIndex(0, 0, 7) == 0, "heatmap origin index")
        check(PowerLogic.heatmapCellIndex(6, 23, 7) == 167, "heatmap last cell index")
        check(PowerLogic.heatmapCellIndex(-1, 0, 7) == -1 && PowerLogic.heatmapCellIndex(7, 0, 7) == -1, "heatmap out-of-range day")
        check(PowerLogic.heatmapCellIndex(0, -1, 7) == -1 && PowerLogic.heatmapCellIndex(0, 24, 7) == -1, "heatmap out-of-range hour")

        // 3. HomePage root mode skips periodic su polling and refreshes only on core state transitions
        check(!PowerLogic.shouldPollDeployerStatus(isVpn = false, busy = false, hasStatus = true), "root mode must not periodically poll Deployer.status")
        check(PowerLogic.shouldPollDeployerStatus(isVpn = true, busy = false, hasStatus = true), "VPN mode keeps lightweight status sync")
        check(!PowerLogic.shouldPollDeployerStatus(isVpn = true, busy = true, hasStatus = true), "busy skips status poll")
        check(PowerLogic.shouldRefreshRootStatusOnCoreChange(isVpn = false, busy = false, previousCoreLoaded = false, nextCoreLoaded = true), "root mode refreshes when core becomes reachable")
        check(PowerLogic.shouldRefreshRootStatusOnCoreChange(isVpn = false, busy = false, previousCoreLoaded = true, nextCoreLoaded = false), "root mode refreshes when core drops")
        check(!PowerLogic.shouldRefreshRootStatusOnCoreChange(isVpn = false, busy = false, previousCoreLoaded = true, nextCoreLoaded = true), "root mode skips refresh when core state unchanged")
        check(!PowerLogic.shouldRefreshRootStatusOnCoreChange(isVpn = true, busy = false, previousCoreLoaded = false, nextCoreLoaded = true), "VPN mode does not trigger root status refresh")

        // 4. CapturePage & StatsPage idle/no-change gating
        check(!PowerLogic.shouldFetchCaptureRequests(false), "capture off skips /capture/requests")
        check(PowerLogic.shouldFetchCaptureRequests(true), "capture on fetches /capture/requests")
        check(PowerLogic.capturePollDelayMs(false) > PowerLogic.capturePollDelayMs(true), "capture off slows status poll cadence")
        check(PowerLogic.hasCaptureRequestsChanged(null, "{\"requests\":[]}"), "initial capture payload counts as changed")
        check(!PowerLogic.hasCaptureRequestsChanged("{\"requests\":[]}", "{\"requests\":[]}"), "identical capture payload skips re-parse")
        check(PowerLogic.hasCaptureRequestsChanged("{\"requests\":[]}", "{\"requests\":[{\"id\":1}]}"), "modified capture payload triggers refresh")
        check(PowerLogic.hasStatsStateChanged(null, listOf("a")), "initial stats state counts as changed")
        check(!PowerLogic.hasStatsStateChanged(listOf("a", 10L), listOf("a", 10L)), "identical stats state skips UI refresh")
        check(PowerLogic.hasStatsStateChanged(listOf("a", 10L), listOf("a", 20L)), "changed stats state triggers UI refresh")

        // 5. PanelActivity pre-load localStorage bootstrap & JS escaping
        val secret = "s\"</script><tag>&'\\n"
        val targetUrl = "http://127.0.0.1:9090/ui/"
        val html = PowerLogic.buildPanelBootstrapHtml("http://127.0.0.1:9090", secret, targetUrl)
        val setItemIdx = html.indexOf("localStorage.setItem(key")
        val replaceIdx = html.indexOf("window.location.replace(")
        check(setItemIdx > 0 && replaceIdx > setItemIdx, "bootstrap writes localStorage before navigating to panel URL")
        check(!html.contains("</script><tag>"), "jsStringLiteral escapes </script> and HTML special chars")
        check(html.contains("\\u003c/script\\u003e"), "script-closing sequence escaped with unicode")
        println("  power optimizations: chart gating, heatmap indexing, root su gating, capture/stats dedupe, panel bootstrap")
        dev.calibox.android.AndroidStartRegressionTests.runAll()
    }
}
