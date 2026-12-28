package dev.calibox.android.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import dev.calibox.android.AtomicFiles
import dev.calibox.android.CoreApi
import dev.calibox.android.VpnCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Android physical network detector, cross-process config bridge (`:service` <-> UI),
 * network-aware Selector/Dialer rule executor, and opt-in background latency probe runner.
 */
internal object NetworkRuntime {
    private const val CONFIG_FILE = "network-aware.json"
    private const val HEALTH_FILE = "node-health.json"
    private val PROBE_GROUP_TYPES = setOf("Selector", "URLTest", "Fallback", "LoadBalance")

    /** How often a switch is tried, for a core that is not ready yet. */
    private const val SWITCH_ATTEMPTS = 3

    private val tickBusy = AtomicBoolean(false)
    private val stateLock = Any()
    private var lastFingerprint: String = ""
    private var lastConfigMtime: Long = -1L
    private var lastAutoProbeElapsedMs: Long = -1L
    private var cachedConfig: Pair<Long, Config>? = null
    private var pendingActions: List<NetworkSwitchRules.SwitchAction> = emptyList()
    private var attemptsLeft = 0
    private val activeRulesByTarget = LinkedHashMap<String, Pair<String, String>>()

    data class Config(
        val autoBackgroundProbe: Boolean = false,
        val backgroundProbeIntervalMins: Int = 15,
        val testUrl: String = Prefs.DEFAULT_TEST_URL,
        val testTimeoutMs: Int = 5000,
        val rules: List<NetworkSwitchRules.Rule> = emptyList()
    )

    fun configFile(context: Context): File =
        File(VpnCore.storage(context), CONFIG_FILE)

    fun healthFile(context: Context): File =
        File(VpnCore.storage(context), HEALTH_FILE)

    fun normalizeIntervalMins(mins: Int): Int = when {
        mins <= 5 -> 5
        mins <= 15 -> 15
        mins <= 30 -> 30
        else -> 60
    }

    fun loadConfig(context: Context): Config {
        val file = configFile(context)
        if (file.isFile) {
            try {
                val root = JSONObject(String(file.readBytes(), StandardCharsets.UTF_8))
                val rulesArr = root.optJSONArray("rules")
                val rules = ArrayList<NetworkSwitchRules.Rule>()
                if (rulesArr != null) {
                    for (i in 0 until rulesArr.length()) {
                        rulesArr.optJSONObject(i)?.let { rules.add(NetworkSwitchRules.Rule.fromJson(it)) }
                    }
                }
                return Config(
                    autoBackgroundProbe = root.optBoolean("autoBackgroundProbe", false),
                    backgroundProbeIntervalMins = normalizeIntervalMins(
                        root.optInt("backgroundProbeIntervalMins", 15)
                    ),
                    testUrl = root.optString("testUrl", Prefs.DEFAULT_TEST_URL)
                        .ifBlank { Prefs.DEFAULT_TEST_URL },
                    testTimeoutMs = root.optInt("testTimeoutMs", 5000).coerceIn(1000, 30000),
                    rules = rules
                )
            } catch (_: Exception) {
            }
        }
        val prefs = Prefs.get(context)
        return Config(
            autoBackgroundProbe = prefs.getBoolean(Prefs.AUTO_BG_PROBE, false),
            backgroundProbeIntervalMins = normalizeIntervalMins(
                prefs.getInt(Prefs.BG_PROBE_INTERVAL_MINS, 15)
            ),
            testUrl = prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL)
                .orEmpty()
                .ifBlank { Prefs.DEFAULT_TEST_URL },
            testTimeoutMs = prefs.getInt(Prefs.TEST_TIMEOUT, 5000).coerceIn(1000, 30000),
            rules = NetworkSwitchRules.parseRulesJson(prefs.getString(Prefs.NETWORK_SWITCH_RULES, ""))
        )
    }

    fun saveConfig(context: Context, config: Config) {
        val normalized = config.copy(
            backgroundProbeIntervalMins = normalizeIntervalMins(config.backgroundProbeIntervalMins),
            testUrl = config.testUrl.trim().ifEmpty { Prefs.DEFAULT_TEST_URL },
            testTimeoutMs = config.testTimeoutMs.coerceIn(1000, 30000)
        )
        val rulesJson = JSONArray()
        for (rule in normalized.rules) rulesJson.put(rule.toJson())

        val root = JSONObject()
            .put("version", 1)
            .put("autoBackgroundProbe", normalized.autoBackgroundProbe)
            .put("backgroundProbeIntervalMins", normalized.backgroundProbeIntervalMins)
            .put("testUrl", normalized.testUrl)
            .put("testTimeoutMs", normalized.testTimeoutMs)
            .put("rules", rulesJson)

        try {
            val file = configFile(context)
            file.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
            AtomicFiles.write(file, root.toString(2))
        } catch (_: Exception) {
        }

        Prefs.get(context).edit()
            .putBoolean(Prefs.AUTO_BG_PROBE, normalized.autoBackgroundProbe)
            .putInt(Prefs.BG_PROBE_INTERVAL_MINS, normalized.backgroundProbeIntervalMins)
            .putString(Prefs.NETWORK_SWITCH_RULES, rulesJson.toString())
            .apply()
    }

    /** Syncs current test URL and timeout from UI preferences into the cross-process file. */
    fun syncTestingPrefs(context: Context) {
        val prefs = Prefs.get(context)
        val current = loadConfig(context)
        saveConfig(
            context,
            current.copy(
                testUrl = prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL)
                    .orEmpty()
                    .ifBlank { Prefs.DEFAULT_TEST_URL },
                testTimeoutMs = prefs.getInt(Prefs.TEST_TIMEOUT, 5000)
            )
        )
    }

    /**
     * Inspects physical non-VPN networks via ConnectivityManager so VPN TUN (`172.19.0.1/30`)
     * never masks the underlying Wi-Fi / Ethernet / Cellular network. Requires zero location permissions.
     */
    fun detectEnvironment(context: Context): NetworkSwitchRules.Environment {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return NetworkSwitchRules.Environment(fingerprint = "offline", transport = "offline")

        var bestNet: Network? = null
        var bestCaps: NetworkCapabilities? = null
        var bestScore = -1

        val candidates = try {
            cm.allNetworks
        } catch (_: Exception) {
            emptyArray()
        }
        val active = try {
            cm.activeNetwork
        } catch (_: Exception) {
            null
        }

        for (net in candidates) {
            val caps = try {
                cm.getNetworkCapabilities(net)
            } catch (_: Exception) {
                null
            } ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                continue
            }
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val transportRank = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 40
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 30
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 20
                else -> 10
            }
            val score = (if (validated) 100 else 0) + (if (net == active) 5 else 0) + transportRank
            if (score > bestScore) {
                bestScore = score
                bestNet = net
                bestCaps = caps
            }
        }

        val chosenNet = bestNet
            ?: return NetworkSwitchRules.Environment(fingerprint = "offline", transport = "offline")
        val caps = bestCaps!!
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }

        val linkProps: LinkProperties? = try {
            cm.getLinkProperties(chosenNet)
        } catch (_: Exception) {
            null
        }

        val iface = linkProps?.interfaceName
        var localIp: String? = null
        var subnetCidr: String? = null
        var gateway: String? = null

        if (linkProps != null) {
            for (la in linkProps.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    val host = addr.hostAddress
                    if (!host.isNullOrEmpty()) {
                        localIp = host
                        subnetCidr = ipv4CidrFromPrefix(addr.address, la.prefixLength)
                            ?: NetworkSwitchRules.ipv4To24Cidr(host)
                        break
                    }
                }
            }
            for (route in linkProps.routes) {
                val gw = route.gateway
                if (route.isDefaultRoute && gw is Inet4Address && !gw.isAnyLocalAddress) {
                    gateway = gw.hostAddress
                    break
                }
            }
        }

        val fp = NetworkSwitchRules.buildDesensitizedFingerprint(
            transport = transport,
            subnetCidr = subnetCidr,
            gateway = gateway,
            hwHint = null,
            iface = iface
        )
        return NetworkSwitchRules.Environment(
            fingerprint = fp,
            transport = transport,
            interfaceName = iface,
            localIp = localIp,
            subnetCidr = subnetCidr,
            gateway = gateway,
            ssid = null
        )
    }

    private fun ipv4CidrFromPrefix(rawBytes: ByteArray, prefixLen: Int): String? {
        if (rawBytes.size != 4 || prefixLen !in 1..32) return null
        val p = prefixLen.coerceAtMost(24) // bucket /24 or broader for stable LAN fingerprint
        val ipInt = ((rawBytes[0].toLong() and 0xff) shl 24) or
            ((rawBytes[1].toLong() and 0xff) shl 16) or
            ((rawBytes[2].toLong() and 0xff) shl 8) or
            (rawBytes[3].toLong() and 0xff)
        val mask = (0xffff_ffffL shl (32 - p)) and 0xffff_ffffL
        val net = ipInt and mask
        val o0 = (net ushr 24) and 0xff
        val o1 = (net ushr 16) and 0xff
        val o2 = (net ushr 8) and 0xff
        val o3 = net and 0xff
        return "$o0.$o1.$o2.$o3/$p"
    }

    /**
     * Called from StatusService's background worker and VpnCoreService's physical network callback.
     * Applies matching network-aware Selector/Dialer rules on network/rule transitions and executes
     * optional background group latency probing only when `autoBackgroundProbe == true` and `!deviceIdle`.
     */
    fun onDaemonTick(
        context: Context,
        port: Int,
        secret: String,
        deviceIdle: Boolean,
        forceImmediate: Boolean = false
    ) {
        if (port <= 0) return
        if (!tickBusy.compareAndSet(false, true)) return
        try {
            val file = configFile(context)
            val mtime = if (file.isFile) file.lastModified() else 0L
            val cfg: Config
            synchronized(stateLock) {
                cfg = cachedConfig?.takeIf { it.first == mtime }?.second
                    ?: loadConfig(context).also { cachedConfig = mtime to it }
                if (cfg.rules.isEmpty() && activeRulesByTarget.isEmpty() && !cfg.autoBackgroundProbe) {
                    pendingActions = emptyList()
                    return
                }
            }
            val env = detectEnvironment(context)

            val actions: List<NetworkSwitchRules.SwitchAction>
            synchronized(stateLock) {
                if (forceImmediate || env.fingerprint != lastFingerprint || mtime != lastConfigMtime) {
                    pendingActions = NetworkSwitchRules.evaluate(env, cfg.rules, activeRulesByTarget)
                    attemptsLeft = SWITCH_ATTEMPTS
                }
                lastFingerprint = env.fingerprint
                lastConfigMtime = mtime
                actions = if (attemptsLeft > 0) pendingActions else emptyList()
                if (attemptsLeft > 0) attemptsLeft--
            }
            if (actions.isNotEmpty()) {
                val failed = actions.filterNot { applySwitchAction(port, secret, it) }
                synchronized(stateLock) { pendingActions = failed }
            }
            // The network callback must not wait for a probe. The next poll does it.
            if (forceImmediate) return

            if (!cfg.autoBackgroundProbe || deviceIdle || env.transport == "offline") {
                return
            }

            val nowElapsed = SystemClock.elapsedRealtime()
            val intervalMs = cfg.backgroundProbeIntervalMins.coerceAtLeast(5) * 60_000L
            val due = synchronized(stateLock) {
                if (lastAutoProbeElapsedMs < 0L || nowElapsed - lastAutoProbeElapsedMs >= intervalMs) {
                    lastAutoProbeElapsedMs = nowElapsed
                    true
                } else {
                    false
                }
            }
            if (due) {
                thread(name = "calibox-probe") {
                    try {
                        runBackgroundGroupProbe(context, port, secret, env.fingerprint, cfg)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            tickBusy.set(false)
        }
    }

    /** Immediately applies matching rules from the UI via the active Controller (supports API_MANUAL). */
    fun applyRulesWithController(context: Context, api: Controller): Int {
        if (api.port <= 0) return 0
        val cfg = loadConfig(context)
        val env = detectEnvironment(context)
        val actions = synchronized(stateLock) {
            lastFingerprint = env.fingerprint
            lastConfigMtime = configFile(context).let { if (it.isFile) it.lastModified() else 0L }
            NetworkSwitchRules.evaluate(env, cfg.rules, activeRulesByTarget)
        }
        var applied = 0
        for (action in actions) {
            val ok = try {
                val encoded = Controller.encode(action.targetName)
                val path = if (action.targetKind == "dialer") "/dialers/$encoded" else "/proxies/$encoded"
                val body = JSONObject().put("name", action.choice).toString()
                api.call("PUT", path, body, 5000).ok()
            } catch (_: Exception) {
                false
            }
            if (ok) applied++
        }
        return applied
    }

    private fun applySwitchAction(
        port: Int,
        secret: String,
        action: NetworkSwitchRules.SwitchAction
    ): Boolean {
        return try {
            val encoded = Controller.encode(action.targetName)
            val path = if (action.targetKind == "dialer") "/dialers/$encoded" else "/proxies/$encoded"
            val body = JSONObject().put("name", action.choice).toString()
            val res = CoreApi.request(port, secret, path, "PUT", body)
            res.code in 200..299
        } catch (_: Exception) {
            false
        }
    }

    private fun runBackgroundGroupProbe(
        context: Context,
        port: Int,
        secret: String,
        fingerprint: String,
        cfg: Config
    ) {
        val snap = CoreApi.request(port, secret, "/proxies", "GET", "")
        if (snap.code != 200 || snap.json == null) return
        val proxiesObj = snap.json.optJSONObject("proxies") ?: return

        val candidateGroups = ArrayList<String>()
        val keys = proxiesObj.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name == "GLOBAL") continue
            val item = proxiesObj.optJSONObject(name) ?: continue
            val type = item.optString("type", "")
            val all = item.optJSONArray("all")
            if (type in PROBE_GROUP_TYPES && all != null && all.length() > 0) {
                candidateGroups.add(name)
                if (candidateGroups.size >= 3) break
            }
        }
        if (candidateGroups.isEmpty()) return

        val measured = LinkedHashMap<String, Int>()
        val urlEnc = Controller.encode(cfg.testUrl)
        val timeout = cfg.testTimeoutMs
        for (group in candidateGroups) {
            val path = "/group/${Controller.encode(group)}/delay?url=$urlEnc&timeout=$timeout"
            val res = CoreApi.request(port, secret, path, "GET", "", timeout + 2000)
            if (res.code == 200 && res.json != null) {
                val mIter = res.json.keys()
                while (mIter.hasNext()) {
                    val member = mIter.next()
                    val v = LatencyResults.value(res.json.opt(member)) ?: continue
                    measured[member] = v
                }
            } else if (res.code == 504) {
                val members = proxiesObj.optJSONObject(group)?.optJSONArray("all")
                if (members != null) {
                    for (i in 0 until members.length()) {
                        val m = members.optString(i, "")
                        if (m.isNotEmpty() && !measured.containsKey(m)) measured[m] = 0
                    }
                }
            }
        }
        if (measured.isNotEmpty()) {
            NodeHealth.recordProbes(healthFile(context), fingerprint, measured)
        }
    }
}
