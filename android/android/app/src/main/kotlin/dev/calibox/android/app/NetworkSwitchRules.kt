package dev.calibox.android.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-JVM network fingerprinting and network-aware Selector / Dialer auto-switch evaluation.
 * Shares identical schema and matching rules with Calibox Desktop (`src-tauri/src/network.rs`).
 */
internal object NetworkSwitchRules {
    data class Environment(
        val fingerprint: String,
        val transport: String,
        val interfaceName: String? = null,
        val localIp: String? = null,
        val subnetCidr: String? = null,
        val gateway: String? = null,
        val ssid: String? = null
    )

    data class Rule(
        val id: String,
        val name: String,
        val enabled: Boolean = true,
        val transport: String = "any",
        val cidr: String = "",
        val gateway: String = "",
        val ssid: String = "",
        val fingerprint: String = "",
        val targetKind: String = "group",
        val targetName: String,
        val choice: String,
        val fallbackChoice: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("enabled", enabled)
            .put("transport", transport)
            .put("cidr", cidr)
            .put("gateway", gateway)
            .put("ssid", ssid)
            .put("fingerprint", fingerprint)
            .put("targetKind", targetKind)
            .put("targetName", targetName)
            .put("choice", choice)
            .put("fallbackChoice", fallbackChoice)

        companion object {
            fun fromJson(obj: JSONObject): Rule = Rule(
                id = obj.optString("id", "").ifEmpty { System.currentTimeMillis().toString() },
                name = obj.optString("name", ""),
                enabled = obj.optBoolean("enabled", true),
                transport = obj.optString("transport", "any"),
                cidr = obj.optString("cidr", ""),
                gateway = obj.optString("gateway", ""),
                ssid = obj.optString("ssid", ""),
                fingerprint = obj.optString("fingerprint", ""),
                targetKind = obj.optString("targetKind", "group"),
                targetName = obj.optString("targetName", ""),
                choice = obj.optString("choice", ""),
                fallbackChoice = obj.optString("fallbackChoice", "")
            )
        }
    }

    data class SwitchAction(
        val targetKind: String,
        val targetName: String,
        val choice: String,
        val ruleId: String?
    )

    fun buildDesensitizedFingerprint(
        transport: String,
        subnetCidr: String?,
        gateway: String?,
        hwHint: String? = null,
        iface: String? = null
    ): String {
        if (transport == "offline") return "offline"
        val cellIface = if (transport == "cellular") iface.orEmpty() else ""
        val seed = "calibox-net-fp-v1|$transport|${subnetCidr.orEmpty()}|${gateway.orEmpty()}|${hwHint.orEmpty()}|$cellIface"
        val hex = BackupCrypto.sha256Hex(seed.toByteArray(Charsets.UTF_8))
        val prefix = when (transport) {
            "wifi" -> "wifi"
            "ethernet" -> "eth"
            "cellular" -> "cell"
            else -> "net"
        }
        return "$prefix:${hex.substring(0, 10)}"
    }

    fun ipv4To24Cidr(ip: String): String? {
        val octets = parseIpv4(ip) ?: return null
        return "${octets[0]}.${octets[1]}.${octets[2]}.0/24"
    }

    private fun parseIpv4(raw: String): IntArray? {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    private fun ipv4ToUInt(octets: IntArray): Long {
        return ((octets[0].toLong() and 0xff) shl 24) or
            ((octets[1].toLong() and 0xff) shl 16) or
            ((octets[2].toLong() and 0xff) shl 8) or
            (octets[3].toLong() and 0xff)
    }

    fun ipMatchesCidr(ipStr: String, cidrStr: String): Boolean {
        val ipTrim = ipStr.trim()
        val cidrTrim = cidrStr.trim()
        if (ipTrim.isEmpty() || cidrTrim.isEmpty()) return false
        val slash = cidrTrim.indexOf('/')
        val netPart = if (slash >= 0) cidrTrim.substring(0, slash).trim() else cidrTrim
        val prefixPart = if (slash >= 0) cidrTrim.substring(slash + 1).trim() else null

        val ip4 = parseIpv4(ipTrim)
        val net4 = parseIpv4(netPart)
        if (ip4 != null && net4 != null) {
            val prefix = if (prefixPart != null) {
                val p = prefixPart.toIntOrNull() ?: return false
                if (p !in 0..32) return false
                p
            } else {
                32
            }
            if (prefix == 0) return true
            val mask = (0xffff_ffffL shl (32 - prefix)) and 0xffff_ffffL
            return (ipv4ToUInt(ip4) and mask) == (ipv4ToUInt(net4) and mask)
        }
        return false
    }

    fun ruleMatchesEnvironment(rule: Rule, env: Environment): Boolean {
        if (!rule.enabled || env.transport == "offline") return false
        if (rule.targetName.trim().isEmpty() || rule.choice.trim().isEmpty()) return false

        val t = rule.transport.trim().lowercase()
        val hasTransport = t.isNotEmpty() && t != "any"
        val hasCidr = rule.cidr.trim().isNotEmpty()
        val hasGw = rule.gateway.trim().isNotEmpty()
        val hasSsid = rule.ssid.trim().isNotEmpty()
        val hasFp = rule.fingerprint.trim().isNotEmpty()

        if (!(hasTransport || hasCidr || hasGw || hasSsid || hasFp)) return false
        if (hasTransport && env.transport.lowercase() != t) return false
        if (hasFp && env.fingerprint != rule.fingerprint.trim()) return false
        if (hasGw) {
            val gw = env.gateway?.trim() ?: return false
            if (gw != rule.gateway.trim()) return false
        }
        if (hasCidr) {
            val cidr = rule.cidr.trim()
            val localOk = env.localIp?.let { ipMatchesCidr(it, cidr) } == true
            val gwOk = env.gateway?.let { ipMatchesCidr(it, cidr) } == true
            val subOk = env.subnetCidr?.equals(cidr, ignoreCase = true) == true
            if (!(localOk || gwOk || subOk)) return false
        }
        if (hasSsid) {
            val want = rule.ssid.trim()
            val ssidOk = env.ssid?.equals(want, ignoreCase = true) == true
            val ifaceOk = env.interfaceName?.equals(want, ignoreCase = true) == true
            if (!(ssidOk || ifaceOk)) return false
        }
        return true
    }

    fun evaluate(
        env: Environment,
        rules: List<Rule>,
        previouslyActiveByTarget: MutableMap<String, Pair<String, String>>
    ): List<SwitchAction> {
        val actions = ArrayList<SwitchAction>()
        val decided = LinkedHashMap<String, SwitchAction>()

        for (rule in rules) {
            if (!rule.enabled) continue
            val kind = if (rule.targetKind.trim().equals("dialer", ignoreCase = true)) "dialer" else "group"
            val target = rule.targetName.trim()
            if (target.isEmpty()) continue
            val key = "$kind:$target"
            if (decided.containsKey(key)) continue
            if (ruleMatchesEnvironment(rule, env)) {
                decided[key] = SwitchAction(kind, target, rule.choice.trim(), rule.id)
                previouslyActiveByTarget[key] = rule.id to rule.fallbackChoice.trim()
            }
        }

        // Keep the fallbacks while offline: a change from Wi-Fi to cellular passes through it.
        if (env.transport == "offline") return ArrayList(decided.values)

        val prevKeys = ArrayList(previouslyActiveByTarget.keys)
        for (key in prevKeys) {
            if (!decided.containsKey(key)) {
                val removed = previouslyActiveByTarget.remove(key)
                val fallback = removed?.second.orEmpty()
                if (fallback.isNotEmpty()) {
                    val colon = key.indexOf(':')
                    val kind = key.substring(0, colon)
                    val target = key.substring(colon + 1)
                    actions.add(SwitchAction(kind, target, fallback, null))
                }
            }
        }
        actions.addAll(decided.values)
        return actions
    }

    fun parseRulesJson(raw: String?): MutableList<Rule> {
        val out = ArrayList<Rule>()
        if (raw.isNullOrBlank()) return out
        return try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out.add(Rule.fromJson(it)) }
            }
            out
        } catch (_: Exception) {
            out
        }
    }

    fun serializeRulesJson(rules: List<Rule>): String {
        val arr = JSONArray()
        for (r in rules) arr.put(r.toJson())
        return arr.toString()
    }
}
