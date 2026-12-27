package org.json

/**
 * Lightweight RFC 8259 org.json implementation for standalone host JVM regression tests
 * (compiled with kotlinc without the Android framework SDK jar).
 */
open class JSONException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class JSONObject() {
    private val map = LinkedHashMap<String, Any?>()

    constructor(source: String) : this() {
        val parser = Tokener(source)
        val parsed = parser.nextValue()
        if (parsed !is JSONObject) throw JSONException("JSONObject text must begin with '{'")
        parser.requireEnd()
        map.putAll(parsed.map)
    }

    fun put(name: String, value: Any?): JSONObject {
        if (value == null) {
            map.remove(name)
        } else {
            map[name] = value
        }
        return this
    }

    fun put(name: String, value: Boolean): JSONObject = put(name, value as Any)
    fun put(name: String, value: Int): JSONObject = put(name, value as Any)
    fun put(name: String, value: Long): JSONObject = put(name, value as Any)
    fun put(name: String, value: Double): JSONObject = put(name, value as Any)

    fun has(name: String): Boolean = map.containsKey(name)

    fun isNull(name: String): Boolean = !map.containsKey(name) || map[name] === NULL

    fun length(): Int = map.size

    fun keys(): Iterator<String> = map.keys.iterator()

    fun opt(name: String): Any? = map[name]

    fun optString(name: String, fallback: String = ""): String {
        val v = map[name]
        if (v == null || v === NULL) return fallback
        return v.toString()
    }

    fun getString(name: String): String {
        val v = map[name]
        if (v == null || v === NULL) throw JSONException("No value for $name")
        return v.toString()
    }

    fun optInt(name: String, fallback: Int = 0): Int {
        val v = map[name] ?: return fallback
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: fallback
            else -> fallback
        }
    }

    fun getInt(name: String): Int {
        val v = map[name] ?: throw JSONException("No value for $name")
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: throw JSONException("Not an int: $name")
            else -> throw JSONException("Not an int: $name")
        }
    }

    fun optLong(name: String, fallback: Long = 0L): Long {
        val v = map[name] ?: return fallback
        return when (v) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: fallback
            else -> fallback
        }
    }

    fun optBoolean(name: String, fallback: Boolean = false): Boolean {
        val v = map[name] ?: return fallback
        return when (v) {
            is Boolean -> v
            is String -> when {
                v.equals("true", ignoreCase = true) -> true
                v.equals("false", ignoreCase = true) -> false
                else -> fallback
            }
            else -> fallback
        }
    }

    fun getBoolean(name: String): Boolean {
        val v = map[name] ?: throw JSONException("No value for $name")
        return when (v) {
            is Boolean -> v
            is String -> when {
                v.equals("true", ignoreCase = true) -> true
                v.equals("false", ignoreCase = true) -> false
                else -> throw JSONException("Not a boolean: $name")
            }
            else -> throw JSONException("Not a boolean: $name")
        }
    }

    fun getDouble(name: String): Double {
        val v = map[name] ?: throw JSONException("No value for $name")
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull() ?: throw JSONException("Not a double: $name")
            else -> throw JSONException("Not a double: $name")
        }
    }

    fun optJSONObject(name: String): JSONObject? = map[name] as? JSONObject

    fun getJSONObject(name: String): JSONObject =
        (map[name] as? JSONObject) ?: throw JSONException("Not a JSONObject: $name")

    fun optJSONArray(name: String): JSONArray? = map[name] as? JSONArray

    fun getJSONArray(name: String): JSONArray =
        (map[name] as? JSONArray) ?: throw JSONException("Not a JSONArray: $name")

    override fun toString(): String = renderValue(this, 0, 0)

    fun toString(indentSpaces: Int): String = renderValue(this, indentSpaces, 0)

    companion object {
        @JvmField
        val NULL: Any = object {
            override fun toString(): String = "null"
        }
    }
}

class JSONArray() {
    internal val items = ArrayList<Any?>()

    constructor(source: String) : this() {
        val parser = Tokener(source)
        val parsed = parser.nextValue()
        if (parsed !is JSONArray) throw JSONException("JSONArray text must begin with '['")
        parser.requireEnd()
        items.addAll(parsed.items)
    }

    constructor(collection: Collection<*>?) : this() {
        if (collection != null) {
            for (item in collection) items.add(item ?: JSONObject.NULL)
        }
    }

    fun length(): Int = items.size

    fun put(value: Any?): JSONArray {
        items.add(value ?: JSONObject.NULL)
        return this
    }

    fun opt(index: Int): Any? = if (index in 0 until items.size) items[index] else null

    fun optString(index: Int, fallback: String = ""): String {
        val v = opt(index)
        if (v == null || v === JSONObject.NULL) return fallback
        return v.toString()
    }

    fun getString(index: Int): String {
        val v = opt(index)
        if (v == null || v === JSONObject.NULL) throw JSONException("No value at $index")
        return v.toString()
    }

    fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray

    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject

    override fun toString(): String = renderValue(this, 0, 0)

    fun toString(indentSpaces: Int): String = renderValue(this, indentSpaces, 0)
}

private class Tokener(private val s: String) {
    private var pos = 0

    private fun skipWs() {
        while (pos < s.length && s[pos] <= ' ') pos++
    }

    fun requireEnd() {
        skipWs()
        if (pos != s.length) throw JSONException("Unexpected trailing characters at $pos")
    }

    fun nextValue(): Any {
        skipWs()
        if (pos >= s.length) throw JSONException("Unexpected end of JSON input")
        return when (s[pos]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't', 'f' -> readBoolean()
            'n' -> readNull()
            else -> readNumber()
        }
    }

    private fun readObject(): JSONObject {
        pos++ // '{'
        val obj = JSONObject()
        skipWs()
        if (pos < s.length && s[pos] == '}') {
            pos++
            return obj
        }
        while (true) {
            skipWs()
            if (pos >= s.length || s[pos] != '"') throw JSONException("Expected string key at $pos")
            val key = readString()
            skipWs()
            if (pos >= s.length || s[pos] != ':') throw JSONException("Expected ':' at $pos")
            pos++
            val value = nextValue()
            obj.put(key, value)
            skipWs()
            if (pos >= s.length) throw JSONException("Unterminated object")
            when (s[pos]) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return obj
                }
                else -> throw JSONException("Expected ',' or '}' at $pos")
            }
        }
    }

    private fun readArray(): JSONArray {
        pos++ // '['
        val arr = JSONArray()
        skipWs()
        if (pos < s.length && s[pos] == ']') {
            pos++
            return arr
        }
        while (true) {
            arr.put(nextValue())
            skipWs()
            if (pos >= s.length) throw JSONException("Unterminated array")
            when (s[pos]) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return arr
                }
                else -> throw JSONException("Expected ',' or ']' at $pos")
            }
        }
    }

    private fun readString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < s.length) {
            val ch = s[pos++]
            if (ch == '"') return sb.toString()
            if (ch == '\\') {
                if (pos >= s.length) throw JSONException("Unterminated escape")
                when (val esc = s[pos++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (pos + 4 > s.length) throw JSONException("Invalid unicode escape")
                        val hex = s.substring(pos, pos + 4)
                        sb.append(hex.toInt(16).toChar())
                        pos += 4
                    }
                    else -> throw JSONException("Invalid escape \\$esc")
                }
            } else {
                sb.append(ch)
            }
        }
        throw JSONException("Unterminated string")
    }

    private fun readBoolean(): Boolean {
        if (s.startsWith("true", pos)) {
            pos += 4
            return true
        }
        if (s.startsWith("false", pos)) {
            pos += 5
            return false
        }
        throw JSONException("Invalid boolean at $pos")
    }

    private fun readNull(): Any {
        if (s.startsWith("null", pos)) {
            pos += 4
            return JSONObject.NULL
        }
        throw JSONException("Invalid null at $pos")
    }

    private fun readNumber(): Number {
        val start = pos
        while (pos < s.length && s[pos] in "0123456789+-.eE") pos++
        val token = s.substring(start, pos)
        if (token.isEmpty()) throw JSONException("Invalid token at $start")
        if ('.' in token || 'e' in token || 'E' in token) {
            return token.toDoubleOrNull() ?: throw JSONException("Invalid number $token")
        }
        val asLong = token.toLongOrNull() ?: throw JSONException("Invalid integer $token")
        return if (asLong in Int.MIN_VALUE..Int.MAX_VALUE) asLong.toInt() else asLong
    }
}

private fun escapeJsonString(s: String): String {
    val sb = StringBuilder(s.length + 2)
    sb.append('"')
    for (ch in s) {
        when (ch) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\b' -> sb.append("\\b")
            '\u000C' -> sb.append("\\f")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (ch.code < 0x20) {
                sb.append(String.format("\\u%04x", ch.code))
            } else {
                sb.append(ch)
            }
        }
    }
    sb.append('"')
    return sb.toString()
}

private fun renderValue(v: Any?, indent: Int, depth: Int): String {
    return when (v) {
        null, JSONObject.NULL -> "null"
        is Boolean, is Number -> v.toString()
        is String -> escapeJsonString(v)
        is JSONObject -> {
            val keys = ArrayList<String>()
            val it = v.keys()
            while (it.hasNext()) keys.add(it.next())
            if (keys.isEmpty()) return "{}"
            val pad = if (indent > 0) " ".repeat(indent * (depth + 1)) else ""
            val closePad = if (indent > 0) " ".repeat(indent * depth) else ""
            val sep = if (indent > 0) ",\n" else ","
            val colon = if (indent > 0) ": " else ":"
            val entries = keys.joinToString(sep) { k ->
                "$pad${escapeJsonString(k)}$colon${renderValue(v.opt(k), indent, depth + 1)}"
            }
            if (indent > 0) "{\n$entries\n$closePad}" else "{$entries}"
        }
        is JSONArray -> {
            if (v.items.isEmpty()) return "[]"
            val pad = if (indent > 0) " ".repeat(indent * (depth + 1)) else ""
            val closePad = if (indent > 0) " ".repeat(indent * depth) else ""
            val sep = if (indent > 0) ",\n" else ","
            val entries = v.items.joinToString(sep) { item ->
                "$pad${renderValue(item, indent, depth + 1)}"
            }
            if (indent > 0) "[\n$entries\n$closePad]" else "[$entries]"
        }
        else -> escapeJsonString(v.toString())
    }
}
