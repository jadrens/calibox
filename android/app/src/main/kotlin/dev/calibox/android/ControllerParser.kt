package dev.calibox.android

/** Pure-Kotlin YAML controller extractor supporting both calibox `api:` blocks and legacy top-level keys. */
internal object ControllerParser {
    data class Result(val address: String?, val port: Int, val secret: String)

    private fun unquoteKey(raw: String): String {
        var key = raw.trim { it <= ' ' }
        if (key.length >= 2 && (key[0] == '"' || key[0] == '\'') && key[key.length - 1] == key[0]) {
            key = key.substring(1, key.length - 1)
        }
        return key
    }

    /** The key of a top-level mapping entry, or null for anything indented, a list or a comment. */
    private fun topLevelKey(line: String): String? {
        if (line.isEmpty()) return null
        val first = line[0]
        if (Character.isWhitespace(first) || first == '#' || first == '-') return null
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        return unquoteKey(line.substring(0, colon))
    }

    fun parse(profile: String): Result {
        var hasApi = false
        var apiEnabled: Boolean? = null
        var apiAddress: String? = null
        var apiSecret: String? = null
        var legacyAddress: String? = null
        var legacySecret: String? = null
        var inApi = false
        var apiIndent = -1

        fun applyApiEntry(key: String, value: String) {
            hasApi = true
            when (key) {
                "enable" -> apiEnabled = when {
                    value.equals("true", ignoreCase = true) -> true
                    value.equals("false", ignoreCase = true) -> false
                    else -> apiEnabled
                }
                "listen" -> apiAddress = value
                "secret" -> apiSecret = value
            }
        }

        for (rawLine in profile.split('\n')) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim { it <= ' ' }
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            var indent = 0
            while (indent < line.length && Character.isWhitespace(line[indent])) indent++

            if (indent == 0) {
                inApi = false
                apiIndent = -1
                val key = topLevelKey(line) ?: continue
                val rawValue = line.substring(line.indexOf(':') + 1)
                val trimmedValue = rawValue.trim { it <= ' ' }
                when (key) {
                    "api" -> if (trimmedValue.startsWith("{")) {
                        hasApi = true
                        for ((k, v) in parseFlowMapping(trimmedValue)) applyApiEntry(k, v)
                    } else if (yamlScalar(rawValue).isEmpty()) {
                        inApi = true
                    }
                    "external-controller" -> legacyAddress = yamlScalar(rawValue)
                    "secret" -> legacySecret = yamlScalar(rawValue)
                }
            } else if (inApi && !trimmed.startsWith("-")) {
                if (apiIndent < 0) apiIndent = indent
                if (indent == apiIndent) {
                    val colon = trimmed.indexOf(':')
                    if (colon > 0) {
                        val key = unquoteKey(trimmed.substring(0, colon))
                        val value = yamlScalar(trimmed.substring(colon + 1))
                        applyApiEntry(key, value)
                    }
                }
            }
        }

        if (apiEnabled == false) {
            return Result(null, 9090, "")
        }
        val defaultApiAddress = if (hasApi) "127.0.0.1:19090" else null
        val address = when {
            !apiAddress.isNullOrEmpty() -> apiAddress
            defaultApiAddress != null -> defaultApiAddress
            else -> legacyAddress
        }
        val secret = apiSecret ?: legacySecret ?: ""
        val fallbackPort = if (hasApi) 19090 else 9090
        var port = fallbackPort
        if (!address.isNullOrEmpty()) {
            val colon = address.lastIndexOf(':')
            if (colon >= 0) {
                address.substring(colon + 1).trim().toIntOrNull()?.let { port = it }
            }
        }
        if (port < 1 || port > 65535) port = fallbackPort
        return Result(if (address.isNullOrEmpty()) null else address, port, secret)
    }

    /** Parses a single-line YAML flow mapping `{ k: v, ... }` respecting quotes and nested braces. */
    private fun parseFlowMapping(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (!raw.startsWith("{")) return result
        var i = 1
        var depth = 1
        var quote = '\u0000'
        val body = StringBuilder()
        while (i < raw.length && depth > 0) {
            val ch = raw[i]
            if (quote != '\u0000') {
                body.append(ch)
                if (quote == '"' && ch == '\\' && i + 1 < raw.length) {
                    body.append(raw[++i])
                } else if (quote == '\'' && ch == '\'' && i + 1 < raw.length && raw[i + 1] == '\'') {
                    body.append(raw[++i])
                } else if (ch == quote) {
                    quote = '\u0000'
                }
            } else {
                when (ch) {
                    '\'', '"' -> {
                        quote = ch
                        body.append(ch)
                    }
                    '{', '[' -> {
                        depth++
                        body.append(ch)
                    }
                    '}', ']' -> {
                        depth--
                        if (depth > 0) body.append(ch)
                    }
                    else -> body.append(ch)
                }
            }
            i++
        }

        val entries = ArrayList<String>()
        val current = StringBuilder()
        quote = '\u0000'
        var nested = 0
        var j = 0
        while (j < body.length) {
            val ch = body[j]
            if (quote != '\u0000') {
                current.append(ch)
                if (quote == '"' && ch == '\\' && j + 1 < body.length) {
                    current.append(body[++j])
                } else if (quote == '\'' && ch == '\'' && j + 1 < body.length && body[j + 1] == '\'') {
                    current.append(body[++j])
                } else if (ch == quote) {
                    quote = '\u0000'
                }
            } else {
                when (ch) {
                    '\'', '"' -> {
                        quote = ch
                        current.append(ch)
                    }
                    '{', '[' -> {
                        nested++
                        current.append(ch)
                    }
                    '}', ']' -> {
                        if (nested > 0) nested--
                        current.append(ch)
                    }
                    ',' -> if (nested == 0) {
                        entries.add(current.toString())
                        current.setLength(0)
                    } else {
                        current.append(ch)
                    }
                    else -> current.append(ch)
                }
            }
            j++
        }
        if (current.isNotEmpty()) entries.add(current.toString())

        for (entry in entries) {
            val trimmed = entry.trim { it <= ' ' }
            if (trimmed.isEmpty()) continue
            var q = '\u0000'
            var colon = -1
            var k = 0
            while (k < trimmed.length) {
                val ch = trimmed[k]
                if (q != '\u0000') {
                    if (q == '"' && ch == '\\' && k + 1 < trimmed.length) k++
                    else if (q == '\'' && ch == '\'' && k + 1 < trimmed.length && trimmed[k + 1] == '\'') k++
                    else if (ch == q) q = '\u0000'
                } else if (ch == '\'' || ch == '"') {
                    q = ch
                } else if (ch == ':') {
                    colon = k
                    break
                }
                k++
            }
            if (colon > 0) {
                val key = unquoteKey(trimmed.substring(0, colon))
                val value = yamlScalar(trimmed.substring(colon + 1))
                result[key] = value
            }
        }
        return result
    }

    /** Enough YAML for a one-line scalar: quotes and trailing comments. */
    fun yamlScalar(raw: String): String {
        var value = raw.trim { it <= ' ' }
        if (value.startsWith("\"")) {
            val out = StringBuilder()
            var i = 1
            while (i < value.length) {
                val ch = value[i]
                if (ch == '\\' && i + 1 < value.length) {
                    out.append(value[++i])
                } else if (ch == '"') {
                    break
                } else {
                    out.append(ch)
                }
                i++
            }
            return out.toString()
        }
        if (value.startsWith("'")) {
            var end = value.indexOf('\'', 1)
            while (end >= 0 && end + 1 < value.length && value[end + 1] == '\'') {
                end = value.indexOf('\'', end + 2)
            }
            return (if (end < 0) value.substring(1) else value.substring(1, end)).replace("''", "'")
        }
        val comment = value.indexOf(" #")
        if (comment >= 0) value = value.substring(0, comment)
        value = value.trim { it <= ' ' }
        if (value.startsWith("#")) return ""
        return if (value.lowercase() == "null") "" else value
    }
}
