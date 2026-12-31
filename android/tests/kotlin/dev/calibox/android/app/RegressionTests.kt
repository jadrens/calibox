package dev.calibox.android.app

import dev.calibox.android.AtomicFiles
import dev.calibox.android.ControllerParser
import dev.calibox.android.CoreReadiness
import dev.calibox.android.app.ProfileDownload.Counting
import dev.calibox.android.app.ProfileDownload.Progress
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.util.List
import java.util.Map
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BooleanSupplier
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Host regressions for file safety, continuous logs, and request ownership.  */
object RegressionTests {
    @Throws(Exception::class)
    @JvmStatic
    fun main(args: Array<String>) {
        atomicWrites()
        profileReplacement()
        continuousLogs()
        latencyResults()
        selectionOrdering()
        readinessTimeout()
        relayNames()
        nodeLabels()
        profileDownloadOptions()
        accentPalettes()
        dialers()
        profileList()
        queryFilter()
        paging()
        controllerParsing()
        backupCryptoAndWebDavSnapshots()
        nodeHealthAndNetworkSwitchRules()
        ExtendedRegressionTests.runAll()
        println("Regression tests passed")
    }

    @Throws(Exception::class)
    private fun atomicWrites() {
        val dir = Files.createTempDirectory("calibox-writes-")
        val file = dir.resolve("config.yaml").toFile()
        val failure = AtomicReference<Throwable?>()
        val gate = CyclicBarrier(2)
        val threads = Array(2) { n ->
            val text = ('A'.code + n).toChar().toString().repeat(131072)
            Thread {
                try {
                    for (i in 0..99) {
                        gate.await()
                        AtomicFiles.write(file, text)
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                    gate.reset()
                }
            }.also(Thread::start)
        }
        for (thread in threads) thread.join(15000)
        for (thread in threads) check(!thread.isAlive(), "writer blocked")
        if (failure.get() != null) throw AssertionError("concurrent write", failure.get())
        val contents = Files.readString(file.toPath())
        check(
            contents == "A".repeat(131072) || contents == "B".repeat(131072),
            "partial file became visible"
        )
        check(dir.toFile().list().size == 1, "temporary file leaked")
        Files.delete(file.toPath())
        Files.delete(dir)
        println("  200 concurrent writes: no failures or partial files")
    }

    @Throws(Exception::class)
    private fun profileReplacement() {
        val dir = Files.createTempDirectory("calibox-profile-")
        val current = dir.resolve("profile.yaml").toFile()
        AtomicFiles.write(current, "original")
        try {
            AtomicFiles.replaceWithBackup(dir.resolve("missing").toFile(), current)
            throw AssertionError("missing staged file accepted")
        } catch (expected: IOException) {
            check(Files.readString(current.toPath()) == "original", "primary lost on failure")
        }
        val staged = AtomicFiles.stage(current)
        Files.writeString(staged.toPath(), "replacement")
        AtomicFiles.replaceWithBackup(staged, current)
        check(Files.readString(current.toPath()) == "replacement", "replacement missing")
        check(Files.readString(dir.resolve("profile.yaml.bak")) == "original", "backup lost")
        Files.delete(current.toPath())
        Files.delete(dir.resolve("profile.yaml.bak"))
        Files.delete(dir)
    }

    private fun continuousLogs() {
        val pending = PendingLogs<Int>(1500)
        var scheduled = 0
        for (i in 0..99999) if (pending.offer(i)) scheduled++
        check(scheduled == 1, "continuous events postpone/reschedule flush")
        check(pending.drain(true).isEmpty(), "paused view changed")
        check(pending.offer(100000), "next flush was not scheduled")
        val latest = pending.drain(false)
        check(
            latest.size == 1500 && latest.get(0) == 98501 && latest.get(1499) == 100000,
            "paused backlog was not bounded to latest logs"
        )
        check(pending.drain(false).isEmpty(), "logs delivered twice")
        println("  100,000 continuous/paused log entries: bounded and flushable")
    }

    private fun nodeLabels() {
        for ((type, transport, label) in listOf(
            Triple("VLESS", "adtp-ftcp-tls", "VLESS AFtls"),
            Triple("LFP", "adtp-udp-quic", "LFP Aquic"),
            Triple("VLESS", "reality", "VLESS reality"),
            Triple("Tsubasa", "faketcp-tls", "Tsubasa Ftls"),
            Triple("Hysteria2", "", "Hysteria2")
        )) check(NodeLabel.type(type, transport) == label, "label of $type over $transport")
        check(NodeLabel.layer("l4ut", true) == "L4UT", "layer of the core")
        check(NodeLabel.layer("", true) == "UDP", "an older core must still show UDP")
        check(NodeLabel.layer("", false).isEmpty(), "an older core without UDP")
    }

    fun check(condition: Boolean, message: String) {
        if (!condition) throw AssertionError(message)
    }

    private fun paging() {
        check(PagerMotion.target(.35f, 0f, 50f, 3) == 0, "short drag must return home")
        check(PagerMotion.target(.65f, 0f, 50f, 3) == 1, "long drag must change page")
        check(PagerMotion.target(.1f, 200f, 50f, 3) == 1, "quick short fling must advance")
        check(PagerMotion.target(.9f, -200f, 50f, 3) == 0, "reverse fling must return")
        check(PagerMotion.target(1.3f, 200f, 50f, 3) == 2, "interrupted motion must resume from position")
        check(PagerMotion.target(1.3f, -200f, 50f, 3) == 1, "reverse interrupted motion")
        check(PagerMotion.target(0f, -200f, 50f, 3) == 0, "fling before first page")
        check(PagerMotion.target(2f, 200f, 50f, 3) == 2, "fling after last page")
        check(PagerMotion.target(1f, 0f, 50f, 3) == 1, "stationary page drifted")
        for (step in 0..200) {
            val position = step / 100f
            var total = 0f
            var center = 0f
            for (i in 0..2) {
                val weight = PagerMotion.weight(position, i)
                total += weight
                center += weight * i
            }
            check(abs(total - 1f) < .0001f, "navigation fades out during swipe")
            check(abs(center - position) < .0001f, "navigation lags behind page position")
        }
        println("  paging: drag/fling/reversal/edges and continuous navigation progress")
    }

    private fun relayNames() {
        val base = "hy2_jpzo1"
        check(base == RelayNames.base(base + "{vhk1u}"), "explicit relay not recognized")
        for (name in List.of<String?>(
            base + "_vhk1u", base + "_custom", base + "{}",
            base + "{ }", "{vhk1u}", base + "{vhk1u}tail", base + "{a}{b}",
            base + "{{vhk1u}}", base + "{vhk1u}\n"
        )) check(RelayNames.base(name) == null, "ordinary or malformed name folded: " + name)
        val names = List.of<String?>(
            base + "{vhk1u}", base, base + "_vhk1u",
            base + "{custom tag}", "missing{relay}"
        )
        val groups = RelayNames.group(names)
        check(
            groups.size == 2 && groups.get(base) == List.of<String?>(base + "{vhk1u}", base + "{custom tag}")
                    && groups.get("missing") == mutableListOf<String?>("missing{relay}"),
            "relay grouping/order changed"
        )
        check(
            RelayNames.group(List.of<String?>(base + "{vhk1u}")) == Map.of<String?, MutableList<String?>?>(
                base,
                List.of<String?>(base + "{vhk1u}")
            ),
            "base-absent relay not folded"
        )
        println("  relay names: explicit trailing braces always fold under base")
    }

    private fun latencyResults() {
        check(
            LatencyResults.key("https://a/", "node") != LatencyResults.key("https://b/", "node"),
            "test URL not isolated"
        )
        check(
            LatencyResults.value(null) == null && LatencyResults.value("0") == null && LatencyResults.value(-1) == null && LatencyResults.value(
                1.5
            ) == null && LatencyResults.value(Double.NaN) == null, "invalid result became a timeout"
        )
        check(
            LatencyResults.value(0) == 0 && LatencyResults.value(125L) == 125,
            "explicit latency result rejected"
        )
        check(
            LatencyResults.probeFailed(504, "Timeout")
                    && LatencyResults.probeFailed(503, "An error occurred in the delay test"),
            "Failed-probe replies rejected"
        )
        check(
            !LatencyResults.probeFailed(401, "Unauthorized") && !LatencyResults.probeFailed(
                504,
                "proxy upstream timeout"
            ) && !LatencyResults.probeFailed(500, "Timeout"), "API failure became a node timeout"
        )
    }

    private fun selectionOrdering() {
        val queue = SelectionQueue("A")
        check("B" == queue.choose("B"), "first PUT missing")
        check(queue.choose("C") == null && queue.choose("D") == null, "concurrent PUT dispatched")
        check(
            "D" == queue.complete("B", false) && "D" == queue.shown(),
            "earlier failure rolled back the latest choice"
        )
        check(queue.complete("D", true) == null && !queue.running(), "queue did not settle")
        check("E" == queue.choose("E"), "next request missing")
        check(queue.complete("E", false) == null && "D" == queue.shown(), "rollback lost last confirmed choice")
        check("F" == queue.choose("F") && queue.choose("D") == null, "return selection not queued")
        check("D" == queue.complete("F", true), "return to original selection skipped")
        check(queue.complete("D", true) == null && !queue.running(), "return selection did not settle")
        println("  rapid choices: serialized, coalesced, and rolled back safely")
    }

    @Throws(Exception::class)
    private fun readinessTimeout() {
        val process = ProcessBuilder("sleep", "5").start()
        try {
            check(
                CoreReadiness.await(process, BooleanSupplier { true }, BooleanSupplier { true }, 1000),
                "ready core rejected"
            )
            val started = System.nanoTime()
            try {
                CoreReadiness.await(process, BooleanSupplier { false }, BooleanSupplier { true }, 30)
                throw AssertionError("living unready core accepted")
            } catch (expected: TimeoutException) {
                check(System.nanoTime() - started < 1000000000L, "timeout waited for process exit")
            }
            check(
                !CoreReadiness.await(process, BooleanSupplier { false }, BooleanSupplier { false }, 1000),
                "cancel ignored"
            )
        } finally {
            process.destroyForcibly()
            process.waitFor()
        }
        println("  living unready core: bounded timeout and cancellation")
    }

    private fun accentPalettes() {
        // The built-in blue round-trips through Lab, and its tone is where the palette puts it.
        val blue = -0xc5a439
        val lch = Palette.lch(blue)
        check(abs(Palette.fromLch(lch[0], lch[1], lch[2]) - blue) == 0, "Lab round trip")
        val seeds = intArrayOf(
            -0xc5a439, -0xff7685, -0xd182ce, -0x4f7700, -0x1f99e6, -0x39d7d8,
            -0x3de7a5, -0x95c04b
        )
        for (seed in seeds) {
            for (dark in booleanArrayOf(false, true)) {
                val palette = Palette.of(seed, dark)
                check(palette.size == Palette.ROLES, "palette has every role")
                // Text on its background keeps at least the WCAG AA ratio for body text.
                check(
                    contrast(palette[Palette.PRIMARY], palette[Palette.ON_PRIMARY]) >= 4.5,
                    "on-primary contrast " + Integer.toHexString(seed) + " dark=" + dark
                )
                check(
                    contrast(palette[Palette.PRIMARY_CONTAINER], palette[Palette.ON_PRIMARY_CONTAINER]) >= 4.5,
                    "container contrast " + Integer.toHexString(seed) + " dark=" + dark
                )
                check(
                    contrast(palette[Palette.SURFACE], palette[Palette.ON_SURFACE]) >= 7,
                    "surface contrast " + Integer.toHexString(seed) + " dark=" + dark
                )
                check(
                    contrast(palette[Palette.SURFACE], palette[Palette.ON_SURFACE_VARIANT]) >= 4.5,
                    "variant contrast " + Integer.toHexString(seed) + " dark=" + dark
                )
                // The accent keeps its hue rather than drifting into grey.
                val primary = Palette.lch(palette[Palette.PRIMARY])
                check(primary[1] > 25, "primary keeps chroma " + Integer.toHexString(seed))
            }
        }
        check(Palette.blend(-0x1, -0x1000000, 0f) == -0x1000000, "blend keeps the lower colour")
        check(Palette.blend(-0x1, -0x1000000, 1f) == -0x1, "blend takes the upper colour")
    }

    private fun dialers() {
        fun item(
            name: String, now: String = "DIRECT", override: String? = null, locked: Boolean = false,
            groups: kotlin.collections.List<Dialers.Group> = emptyList(), candidates: kotlin.collections.List<String>? = null, selected: String = now
        ) = Dialers.Item(name, "DIRECT", override, selected, now, groups, locked, candidates)

        val group = Dialers.Group("hop", "hk", listOf("hk", "us", "tw"))
        val plain = item("a")
        val chained = item("tw", now = "hk", selected = "hop", groups = listOf(group))
        val overridden = item("z", now = "us", override = "us")
        val all = listOf(plain, chained, overridden)
        check(Dialers.visible(all, Dialers.ALL, "") == listOf(overridden, chained, plain), "overridden, chained, rest")
        check(Dialers.visible(all, Dialers.CHAINED, "") == listOf(overridden, chained), "chained view")
        check(Dialers.visible(all, Dialers.OVERRIDDEN, "") == listOf(overridden), "overridden view")
        check(Dialers.visible(all, Dialers.ALL, "HOP") == listOf(chained), "search covers groups")
        check(chained.hop() == "hop (hk)" && plain.hop() == "DIRECT", "hop label")
        check(chained.choices(listOf("a")) == listOf("hk", "us"), "a node can't dial through itself")
        check(plain.choices(listOf("a", "b")) == listOf("DIRECT", "b"), "fallback candidates")
        check(item("c", candidates = listOf("x")).choices(listOf("b")) == listOf("x"), "core candidates win")
        check(!item("c", locked = true, candidates = listOf("x")).editable(listOf("b")), "locked")
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun luminance(argb: Int): Double {
        var total = 0.0
        val weights = doubleArrayOf(0.2126, 0.7152, 0.0722)
        for (i in 0..2) {
            var c = ((argb shr (16 - 8 * i)) and 0xFF) / 255.0
            c = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            total += weights[i] * c
        }
        return total
    }

    private fun queryFilter() {
        val conn = mapOf<String, String?>("host" to "api.github.com:443", "app" to "Chrome", "node" to "TW HK", "net" to "TCP")
        check(QueryFilter.parse("").matches(conn), "empty matches all")
        check(QueryFilter.parse("github host:api app:chrome").matches(conn), "terms combine")
        check(!QueryFilter.parse("github app:firefox").matches(conn), "every term must match")
        check(!QueryFilter.parse("-host:github").matches(conn), "exclusion")
        check(QueryFilter.parse("node:\"tw hk\" -net:udp").matches(conn), "quoted value")
        check(QueryFilter.parse("443").matches(conn) && !QueryFilter.parse("http:x").matches(conn), "unknown field is plain text")
        check(QueryFilter.term("node", "TW HK") == "node:\"TW HK\"", "term quotes spaces")
    }

    private fun profileList() {
        val profiles = Profiles()
        val first = profiles.add("example.com", " https://example.com/sub ")
        check("https://example.com/sub" == first.url && first.remote(), "url trimmed, remote")
        val second = profiles.add("Example.com", "")
        check("Example.com 2" == second.name, "names unique case-insensitively")
        check(!second.remote(), "no url is a local file")
        check(first.id != second.id && first.id.matches("p[0-9a-z]+".toRegex()), "ids distinct and file-safe")
        check("Profile" == profiles.uniqueName("  "), "blank name gets a default")
        profiles.active = first.id
        check(!profiles.canRemove(first.id), "profile in use can't be removed")
        var refused = false
        try {
            profiles.remove(first.id)
        } catch (e: IllegalStateException) {
            refused = true
        }
        check(refused && profiles.get(first.id) != null, "remove of profile in use refused")
        profiles.remove(second.id)
        check(profiles.list.size == 1 && profiles.get(second.id) == null, "other profile removed")
        check(profiles.active() == first, "active entry")
        check("example.com" == Profiles.nameForUrl("https://www.example.com/a?b=c"), "name from url")
        check("" == Profiles.nameForUrl("not a url"), "no name from junk")
        check("work" == Profiles.nameForFile("primary:Download/work.YAML"), "name from file")
        check("a.b" == Profiles.nameForFile("a.b.yml"), "only the yaml extension goes")
        val due = Profiles()
        val stale = due.add("a", "https://a/sub").apply { interval = 6; updated = 0 }
        val fresh = due.add("b", "https://b/sub").apply { interval = 6; updated = 10 * 3_600_000L }
        val off = due.add("c", "https://c/sub").apply { interval = 0 }
        val local = due.add("d", "").apply { interval = 6 }
        due.active = fresh.id
        check(due.due(12 * 3_600_000L) == listOf(stale), "only stale subscriptions with an interval are due")
        check(due.due(17 * 3_600_000L) == listOf(fresh, stale), "the profile in use updates first")
        check(off.id != local.id, "distinct")
        check(dev.calibox.android.Routes.complement(emptyList(), false).joinToString() == "0.0.0.0/0", "nothing excluded")
        val bypass = dev.calibox.android.Routes.complement(listOf("10.0.0.0/8"), false).map { it.toString() }
        check(bypass.size == 8 && "11.0.0.0/8" in bypass && "0.0.0.0/5" in bypass && "128.0.0.0/1" in bypass, "ipv4 complement")
        val v6 = dev.calibox.android.Routes.complement(dev.calibox.android.Routes.LOCAL6, true).map { it.toString() }
        check(dev.calibox.android.Routes.network("172.19.0.1", 30).toString() == "172.19.0.0/30", "route network")
        check(v6.any { it.endsWith("/1") && java.net.InetAddress.getByName(it.substringBefore('/')) == java.net.InetAddress.getByName("::") } && v6.none { it.startsWith("fc") || it.startsWith("fe8") }, "ipv6 complement")
        check(Profiles.urlFromScan(" https://a/sub ") == "https://a/sub", "plain link scanned")
        check(Profiles.urlFromScan("clash://install-config?url=https%3A%2F%2Fa%2Fs%3Ft%3D1&name=x") == "https://a/s?t=1", "clash install link")
        check(Profiles.isShareLinks(" vless://id@a:443#x \n\n# b\nSS://abc\n"), "share links")
        check(!Profiles.isShareLinks("https://a/sub") && !Profiles.isShareLinks("proxies: []") && !Profiles.isShareLinks(""), "not share links")
        check(Profiles.urlFromScan("vmess://abc") == null && Profiles.urlFromScan("clash://install-config?url=file%3A%2F%2Fx") == null, "unsupported codes")
    }

    @Throws(Exception::class)
    private fun profileDownloadOptions() {
        val headers = ProfileDownload.parseHeaders(
            "# comment\n\nAuthorization: Bearer a:b\nuser-agent: one\nUser-Agent:  two \n"
        )
        check(headers.size == 2, "headers deduplicate case-insensitively")
        check("Bearer a:b" == headers.get("Authorization"), "header value keeps colons")
        check(
            "two" == headers.get("User-Agent") && !headers.containsKey("user-agent"),
            "later header wins"
        )
        for (bad in arrayOf<String>("NoColon", ": value", "Bad Name: x", "X: a\u0001b")) {
            var rejected = false
            try {
                ProfileDownload.parseHeaders(bad)
            } catch (e: IllegalArgumentException) {
                rejected = true
            }
            check(rejected, "rejects header " + bad)
        }
        check(ProfileDownload.parseHeaders("").isEmpty(), "empty headers")

        val http = ProfileDownload.parseProxy("127.0.0.1:7890")
        check(http.type() == Proxy.Type.HTTP, "bare proxy is HTTP")
        val address = http.address() as InetSocketAddress
        check(address.getHostString() == "127.0.0.1" && address.getPort() == 7890, "proxy address")
        val socks = ProfileDownload.parseProxy("socks5://[::1]:1080/")
        check(socks.type() == Proxy.Type.SOCKS, "socks5 scheme")
        check((socks.address() as InetSocketAddress).getHostString() == "::1", "IPv6 host")
        check(ProfileDownload.parseProxy(" ") === Proxy.NO_PROXY, "empty proxy")
        for (bad in arrayOf<String>("ftp://h:1", "host", "host:0", "host:70000", "u@host:1", ":80")) {
            var rejected = false
            try {
                ProfileDownload.parseProxy(bad)
            } catch (e: IllegalArgumentException) {
                rejected = true
            }
            check(rejected, "rejects proxy " + bad)
        }
        check(ProfileDownload.coreProxy(0, 0, 0) == null, "no core port")
        check(
            requireNotNull(ProfileDownload.coreProxy(7892, 7890, 7891)).type() == Proxy.Type.HTTP
                    && (requireNotNull(ProfileDownload.coreProxy(7892, 7890, 7891)).address() as InetSocketAddress)
                .getPort() == 7892, "mixed port preferred"
        )
        check(ProfileDownload.coreProxy(0, 0, 7891)?.type() == Proxy.Type.SOCKS, "socks fallback")

        val last = longArrayOf(-1, -1)
        val finished = longArrayOf(-1)
        val progress: Progress = object : Progress {
            override fun update(read: Long, total: Long) {
                last[0] = read
                last[1] = total
            }

            override fun finished(read: Long) {
                finished[0] = read
            }
        }
        val body = ByteArray(300000)
        Counting(
            ByteArrayInputStream(body), body.size.toLong(), progress
        ).use { input ->
            val buffer = ByteArray(16384)
            while (input.read(buffer) != -1) {
            }
            input.read(buffer)
        }
        check(last[0] == body.size.toLong() && last[1] == body.size.toLong(), "final progress reported")
        check(finished[0] == body.size.toLong(), "finish reported once with the full size")
    }

    private fun controllerParsing() {
        val calibox = ControllerParser.parse(
            """
            config:
              mode: rule
            api: # web controller
              enable: true
              listen: 127.0.0.1:19090 # local
              secret: "s3cr#t"
            inbounds: []
            """.trimIndent()
        )
        check(calibox.address == "127.0.0.1:19090", "calibox api.listen address")
        check(calibox.port == 19090, "calibox api.listen port")
        check(calibox.secret == "s3cr#t", "calibox api.secret")

        val legacy = ControllerParser.parse(
            """
            external-controller: 0.0.0.0:9095
            secret: 'my''key'
            """.trimIndent()
        )
        check(legacy.address == "0.0.0.0:9095", "legacy external-controller")
        check(legacy.port == 9095, "legacy port")
        check(legacy.secret == "my'key", "legacy secret")

        val mixed = ControllerParser.parse(
            """
            external-controller: 127.0.0.1:9090
            secret: old
            api:
              listen: '[::1]:19091'
              secret: new
            """.trimIndent()
        )
        check(mixed.address == "[::1]:19091" && mixed.port == 19091 && mixed.secret == "new", "api block wins")

        val empty = ControllerParser.parse("mode: rule\n")
        check(empty.address == null && empty.port == 9090 && empty.secret == "", "defaults when absent")

        val disabled = ControllerParser.parse(
            """
            external-controller: 127.0.0.1:9090
            api:
              enable: false
              listen: 127.0.0.1:19090
            """.trimIndent()
        )
        check(disabled.address == null, "api.enable=false disables controller")

        val flow = ControllerParser.parse(
            """
            config:
              mode: rule
            api: { enable: true, listen: '127.0.0.1:19092', secret: "a,b:c}d" } # inline
            """.trimIndent()
        )
        check(flow.address == "127.0.0.1:19092", "flow mapping listen address")
        check(flow.port == 19092, "flow mapping listen port")
        check(flow.secret == "a,b:c}d", "flow mapping quoted secret")

        val flowDefaultPort = ControllerParser.parse("api: { enable: true, secret: 'k' }\n")
        check(
            flowDefaultPort.address == "127.0.0.1:19090" && flowDefaultPort.port == 19090 && flowDefaultPort.secret == "k",
            "api.enable=true without listen defaults to 19090"
        )

        val blockDefaultPort = ControllerParser.parse(
            """
            api:
              enable: true
            """.trimIndent()
        )
        check(
            blockDefaultPort.address == "127.0.0.1:19090" && blockDefaultPort.port == 19090,
            "block api.enable=true without listen defaults to 19090"
        )

        val flowDisabled = ControllerParser.parse(
            """
            external-controller: 127.0.0.1:9090
            api: { enable: false, listen: '127.0.0.1:19090', secret: 'x' }
            """.trimIndent()
        )
        check(flowDisabled.address == null && flowDisabled.secret == "", "flow api.enable=false disables controller")
        println("  controller parsing: calibox api block, flow mapping, and legacy top-level fallback")
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun backupCryptoAndWebDavSnapshots() {
        // RFC 8439 Section 2.5.2 Poly1305 vector
        val polyKey = hexToBytes("85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b")
        val polyTag = BackupCrypto.poly1305Mac(polyKey, "Cryptographic Forum Research Group".toByteArray(Charsets.UTF_8))
        check(bytesToHex(polyTag) == "a8061dc1305136c6c22b8baf0c0127a9", "RFC 8439 Poly1305 vector")

        // Cross-platform golden PBKDF2-HMAC-SHA256 vector (must match Desktop src-tauri/src/backup.rs)
        val salt = "calibox-salt-001".toByteArray(Charsets.UTF_8)
        val nonce = "caliboxnonce".toByteArray(Charsets.UTF_8)
        val dk = BackupCrypto.pbkdf2HmacSha256("correct-horse-battery".toByteArray(Charsets.UTF_8), salt, 12_000)
        check(
            bytesToHex(dk) == "ddcc2e82b6b9e00d9ef987d6874aea2163b19a5a459f6e252116f7c9f14f44c0",
            "Cross-platform PBKDF2 derived key matches Rust"
        )
        check(
            BackupCrypto.sha256Hex(dk) == "baa32aabf92cb57ee245438c8958e610be056538d70f83ae91cfe42c6c041c14",
            "Cross-platform PBKDF2 key SHA-256 matches Rust"
        )

        val sampleJson = """{"format":"calibox-backup","version":2,"sourcePlatform":"android","profiles":[],"yamls":{}}"""
            .toByteArray(Charsets.UTF_8)
        val encBytes = BackupCrypto.encryptPayload(sampleJson, "correct-horse-battery", salt, nonce, 12_000)
        val envObj = org.json.JSONObject(String(encBytes, Charsets.UTF_8))
        check(envObj.optString("format") == BackupCrypto.FORMAT_ENCRYPTED, "encrypted envelope format")
        val decrypted = BackupCrypto.decryptEnvelope(envObj, "correct-horse-battery")
        check(String(decrypted, Charsets.UTF_8) == String(sampleJson, Charsets.UTF_8), "AEAD roundtrip")

        var rejectedWrongPwd = false
        try {
            BackupCrypto.decryptEnvelope(envObj, "wrong-password")
        } catch (_: IOException) {
            rejectedWrongPwd = true
        }
        check(rejectedWrongPwd, "wrong password rejected")

        // WebDAV PROPFIND parsing & 5-snapshot retention pruning
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/dav/calibox/</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup.json</D:href><D:propstat><D:prop><D:getcontentlength>4096</D:getcontentlength></D:prop></D:propstat></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261221-100000.v2.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261222-100000.v2.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261223-100000.enc.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261224-100000.enc.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261225-100000.enc.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261226-100000.enc.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/calibox-backup-20261227+100000.enc.json</D:href></D:response>
              <D:response><D:href>/dav/calibox/notes.zip</D:href></D:response>
            </D:multistatus>
        """.trimIndent()
        val parsed = BackupCrypto.parseWebdavPropfindSnapshots(xml, "calibox-backup.json")
        check(parsed.size == 8 && parsed[0].isLatest, "PROPFIND parses primary + 7 snapshots only")
        check(parsed.any { it.fileName == "calibox-backup-20261227+100000.enc.json" }, "PROPFIND preserves literal '+'")
        val pruned = BackupCrypto.snapshotsToPrune(parsed, 5)
        check(
            pruned == listOf(
                "calibox-backup-20261222-100000.v2.json",
                "calibox-backup-20261221-100000.v2.json"
            ),
            "Prunes oldest snapshots beyond 5"
        )
        println("  backup v2 crypto: RFC 8439 ChaCha20-Poly1305, Rust-parity PBKDF2, and WebDAV 5-snapshot pruning")
    }

    private fun nodeHealthAndNetworkSwitchRules() {
        val dir = Files.createTempDirectory("calibox-health-")
        val store = dir.resolve("node-health.json").toFile()
        val fpHome = NetworkSwitchRules.buildDesensitizedFingerprint("wifi", "192.168.50.0/24", "192.168.50.1")
        val fpCell = NetworkSwitchRules.buildDesensitizedFingerprint("cellular", null, null, null, "rmnet_data0")
        check(fpHome.startsWith("wifi:") && fpCell.startsWith("cell:") && fpHome != fpCell, "fingerprint prefixes")

        for (d in listOf(42, 48, 45, 52, 60)) {
            NodeHealth.recordProbes(store, fpHome, mapOf("TW-ADTP" to d, "BadNode" to 0))
        }
        NodeHealth.recordProbes(store, fpCell, mapOf("TW-ADTP" to 0, "TW-ADTP-2" to 210))

        val homeSummaries = NodeHealth.loadSummaries(store, fpHome)
        val cellSummaries = NodeHealth.loadSummaries(store, fpCell)
        val good = homeSummaries.getValue("TW-ADTP")
        val bad = homeSummaries.getValue("BadNode")
        check(good.samples == 5 && good.successRate == 100 && good.grade == "good", "good stability grade on Wi-Fi")
        check(bad.samples == 5 && bad.successRate == 0 && bad.grade == "bad", "bad stability grade for dead node")
        check(cellSummaries.getValue("TW-ADTP").successRate == 0, "cellular bucket isolated from Wi-Fi bucket")

        val homeEnv = NetworkSwitchRules.Environment(
            fingerprint = fpHome,
            transport = "wifi",
            interfaceName = "wlan0",
            localIp = "192.168.50.23",
            subnetCidr = "192.168.50.0/24",
            gateway = "192.168.50.1"
        )
        val cellEnv = NetworkSwitchRules.Environment(
            fingerprint = fpCell,
            transport = "cellular",
            interfaceName = "rmnet_data0",
            localIp = "10.120.4.9"
        )
        val rules = listOf(
            NetworkSwitchRules.Rule(
                id = "r-home",
                name = "Home LAN Direct",
                enabled = true,
                transport = "wifi",
                cidr = "192.168.50.0/24",
                gateway = "192.168.50.1",
                targetKind = "group",
                targetName = "HomeNAS",
                choice = "DIRECT",
                fallbackChoice = "TW-ADTP"
            )
        )
        val activeState = LinkedHashMap<String, Pair<String, String>>()
        val joinActions = NetworkSwitchRules.evaluate(homeEnv, rules, activeState)
        check(
            joinActions.size == 1 && joinActions[0].targetName == "HomeNAS" && joinActions[0].choice == "DIRECT",
            "switches group to DIRECT on matching home LAN"
        )
        val offline = NetworkSwitchRules.Environment(fingerprint = "offline", transport = "offline")
        check(NetworkSwitchRules.evaluate(offline, rules, activeState).isEmpty(), "waits for the next network while offline")
        val leaveActions = NetworkSwitchRules.evaluate(cellEnv, rules, activeState)
        check(
            leaveActions.size == 1 && leaveActions[0].targetName == "HomeNAS" && leaveActions[0].choice == "TW-ADTP",
            "restores fallback node on leaving home LAN"
        )
        val steadyActions = NetworkSwitchRules.evaluate(cellEnv, rules, activeState)
        check(steadyActions.isEmpty(), "no duplicate fallback action on steady cellular ticks")
        println("  network-aware health & switching: fingerprint buckets, P50/P95 grading, CIDR match, and leave fallback")
    }
}
