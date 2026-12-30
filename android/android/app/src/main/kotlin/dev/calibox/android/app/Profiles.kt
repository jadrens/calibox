package dev.calibox.android.app

import java.net.URI
import kotlin.math.max

/**
 * The saved profiles and which one is in use. Each profile keeps its own source and download
 * settings; the one in use is what gets installed as the shared clash_profile.yaml. Independent of Android,
 * so the rules are covered by the host regression tests; ProfileStore does the files.
 */
internal class Profiles {
    internal class Entry {
        lateinit var id: String
        lateinit var name: String

        /** Subscription URL; empty for a profile imported from a file.  */
        var url: String = ""
        var headers: String? = ""
        var proxyMode: String? = ProfileDownload.PROXY_DIRECT
        var proxy: String? = ""

        /** When the content last changed, in ms; 0 if it never has.  */
        var updated: Long = 0

        /** Hours between automatic updates of a subscription; 0 turns them off.  */
        var interval: Int = 0

        fun remote(): Boolean {
            return !url.isEmpty()
        }
    }

    val list: MutableList<Entry> = ArrayList<Entry>()

    /** Id of the profile in use, or "" when none is.  */
    var active: String? = ""

    fun get(id: String?): Entry? {
        for (entry in list) if (entry.id == id) return entry
        return null
    }

    fun active(): Entry? {
        return get(active)
    }

    /** Subscriptions whose automatic update interval has passed, the one in use first.  */
    fun due(now: Long): List<Entry> {
        return list.filter { it.remote() && it.interval > 0 && now - it.updated >= it.interval * 3_600_000L }
            .sortedBy { if (it.id == active) 0 else 1 }
    }

    /** True when at least one subscription has automatic updates enabled.  */
    fun hasAutoUpdate(): Boolean {
        return list.any { it.remote() && it.interval > 0 }
    }

    /** A new entry with a fresh id and a name that no other profile has.  */
    fun add(name: String?, url: String?): Entry {
        val entry = Entry()
        entry.id = newId()
        entry.name = uniqueName(name)
        entry.url = if (url == null) "" else url.trim { it <= ' ' }
        list.add(entry)
        return entry
    }

    /** The profile in use can't be removed; switch first, so the core always has one.  */
    fun canRemove(id: String): Boolean {
        return get(id) != null && id != active
    }

    fun remove(id: String) {
        check(canRemove(id)) { "profile in use" }
        list.remove(get(id))
    }

    /** Short, file-name safe, and different from every existing id.  */
    fun newId(): String {
        var seed = System.currentTimeMillis()
        while (true) {
            val id = "p" + seed.toString(36)
            if (get(id) == null) return id
            seed++
        }
    }

    /** "name", or "name 2", "name 3"… when it is taken (case-insensitively).  */
    fun uniqueName(base: String?): String {
        val name = if (base == null || base.trim { it <= ' ' }.isEmpty()) "Profile" else base.trim { it <= ' ' }
        if (!taken(name)) return name
        var i = 2
        while (true) {
            val candidate = name + " " + i
            if (!taken(candidate)) return candidate
            i++
        }
    }

    private fun taken(name: String): Boolean {
        for (entry in list) if (entry.name.lowercase() == name.lowercase()) return true
        return false
    }

    companion object {
        /** Whether the text is a list of nodes such as vless://…, which the core reads.  */
        fun isShareLinks(text: String): Boolean {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            return lines.isNotEmpty() && lines.all { SHARE_LINK.containsMatchIn(it) }
        }

        private val SHARE_LINK = Regex(
            "^(vless|hysteria2|hy2|tuic|anytls|ss|naive\\+https|naive\\+quic|sudoku|tsudoku|tsubasa)://.", RegexOption.IGNORE_CASE
        )

        /** The subscription URL in a scanned code: a plain http(s) link or clash://install-config?url=…  */
        fun urlFromScan(text: String): String? {
            val value = text.trim()
            if (value.startsWith("http://", true) || value.startsWith("https://", true)) return value
            val match = Regex("^(clash|clashmeta|calibox|flclash)://install-config\\?(.*)$", RegexOption.IGNORE_CASE).find(value)
                ?: return null
            for (part in match.groupValues[2].split('&')) {
                if (!part.startsWith("url=")) continue
                val url = java.net.URLDecoder.decode(part.substring(4), "UTF-8")
                return if (url.startsWith("http://", true) || url.startsWith("https://", true)) url else null
            }
            return null
        }

        /** The host of a subscription URL without "www.", as a default name; "" if there is none.  */
        fun nameForUrl(url: String): String {
            try {
                val host = URI(url.trim { it <= ' ' }).getHost()
                if (host == null) return ""
                return if (host.startsWith("www.")) host.substring(4) else host
            } catch (e: Exception) {
                return ""
            }
        }

        /** A picked file's name without a YAML extension.  */
        fun nameForFile(file: String?): String {
            if (file == null) return ""
            var name = file
            val slash = max(name.lastIndexOf('/'), name.lastIndexOf(':'))
            if (slash >= 0) name = name.substring(slash + 1)
            val lower = name.lowercase()
            if (lower.endsWith(".yaml")) name = name.substring(0, name.length - 5)
            else if (lower.endsWith(".yml")) name = name.substring(0, name.length - 4)
            return name.trim { it <= ' ' }
        }
    }
}
