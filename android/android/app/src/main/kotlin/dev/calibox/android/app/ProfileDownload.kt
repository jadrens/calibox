package dev.calibox.android.app

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.math.min

/**
 * Subscription download with user headers, an optional proxy and byte progress. Plain Java, so
 * the parsing is covered by the host regression tests.
 */
internal object ProfileDownload {
    const val PROXY_DIRECT: String = "direct"
    const val PROXY_CORE: String = "core"
    const val PROXY_CUSTOM: String = "custom"

    const val DEFAULT_USER_AGENT: String = "clash.meta"

    /**
     * One "Name: value" per line; blank lines and lines starting with # are skipped. Later lines
     * replace earlier ones with the same name, case-insensitively, as HTTP treats them.
     */
    fun parseHeaders(text: String?): MutableMap<String?, String?> {
        val headers: MutableMap<String?, String?> = LinkedHashMap<String?, String?>()
        val names: MutableMap<String?, String?> = LinkedHashMap<String?, String?>()
        if (text == null) return headers
        var number = 0
        for (raw in text.split("\n".toRegex()).toTypedArray()) {
            number++
            val line = raw.trim { it <= ' ' }
            if (line.isEmpty() || line.startsWith("#")) continue
            val colon = line.indexOf(':')
            require(colon > 0) { "line " + number + ": expected Name: value" }
            val name = line.substring(0, colon).trim { it <= ' ' }
            val value = line.substring(colon + 1).trim { it <= ' ' }
            require(isToken(name)) { "line " + number + ": invalid header name" }
            for (i in 0..<value.length) {
                val ch = value.get(i)
                require(!(ch.code < 0x20 && ch != '\t' || ch.code == 0x7f)) { "line " + number + ": invalid character in value" }
            }
            val previous = names.put(name.lowercase(), name)
            if (previous != null) headers.remove(previous)
            headers.put(name, value)
        }
        return headers
    }

    private fun isToken(name: String): Boolean {
        if (name.isEmpty()) return false
        for (i in 0..<name.length) {
            val ch = name.get(i)
            val ok =
                ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9' || "!#$%&'*+-.^_`|~".indexOf(
                    ch
                ) >= 0
            if (!ok) return false
        }
        return true
    }

    /**
     * `http://host:port`, `socks5://host:port` or a bare `host:port` (HTTP).
     * IPv6 hosts go in brackets. An empty string means no proxy.
     */
    fun parseProxy(spec: String?): Proxy {
        var value = if (spec == null) "" else spec.trim { it <= ' ' }
        if (value.isEmpty()) return Proxy.NO_PROXY
        var type = Proxy.Type.HTTP
        val scheme = value.indexOf("://")
        if (scheme >= 0) {
            val name = value.substring(0, scheme).lowercase()
            if (name == "socks5" || name == "socks" || name == "socks5h") type = Proxy.Type.SOCKS
            else require(name == "http") { "unsupported proxy scheme " + name }
            value = value.substring(scheme + 3)
        }
        if (value.endsWith("/")) value = value.substring(0, value.length - 1)
        val colon = value.lastIndexOf(':')
        require(!(colon <= 0 || colon == value.length - 1)) { "expected host:port" }
        var host = value.substring(0, colon)
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length - 1)
        require(!(host.isEmpty() || host.indexOf('/') >= 0 || host.indexOf('@') >= 0)) { "expected host:port" }
        val port: Int
        try {
            port = value.substring(colon + 1).toInt()
        } catch (e: NumberFormatException) {
            throw IllegalArgumentException("invalid port")
        }
        require(!(port < 1 || port > 65535)) { "invalid port" }
        return Proxy(type, InetSocketAddress.createUnresolved(host, port))
    }

    /** The local listener of a running core, preferring mixed, then HTTP, then SOCKS.  */
    fun coreProxy(mixedPort: Int, httpPort: Int, socksPort: Int): Proxy? {
        if (mixedPort > 0) return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", mixedPort))
        if (httpPort > 0) return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", httpPort))
        if (socksPort > 0) return Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", socksPort))
        return null
    }

    /** Opens the subscription; the returned stream reports progress while it is read.  */
    @Throws(IOException::class)
    fun open(
        address: String, headers: MutableMap<String?, String?>, proxy: Proxy?,
        progress: Progress?
    ): InputStream {
        val url = URL(address)
        val connection = (if (proxy == null)
            url.openConnection()
        else
            url.openConnection(proxy)) as HttpURLConnection
        connection.setConnectTimeout(15000)
        connection.setReadTimeout(30000)
        connection.setInstanceFollowRedirects(true)
        connection.setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
        for (header in headers.entries) connection.setRequestProperty(header.key, header.value)
        val code: Int
        try {
            code = connection.getResponseCode()
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
        if (code != 200) {
            connection.disconnect()
            throw HttpStatusException(code)
        }
        val total = connection.getContentLengthLong()
        val body = connection.getInputStream()
        if (progress == null) return body
        progress.update(0, total)
        return Counting(body, total, progress)
    }

    internal interface Progress {
        /** Bytes read so far and the advertised length, or -1 when the server sent none.  */
        fun update(read: Long, total: Long)

        /** The body has been read completely.  */
        fun finished(read: Long)
    }

    internal class HttpStatusException(val code: Int) : IOException("HTTP " + code)

    /** Reports at most every 100 ms, plus once at the end of the body.  */
    internal class Counting(`in`: InputStream?, private val total: Long, private val progress: Progress?) :
        FilterInputStream(`in`) {
        private var read: Long = 0
        private var reported: Long = 0
        private var done = false

        @Throws(IOException::class)
        override fun read(): Int {
            val value = super.read()
            count(if (value < 0) -1 else 1)
            return value
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray?, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, length)
            count(count)
            return count
        }

        @Throws(IOException::class)
        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0) count(min(Int.MAX_VALUE.toLong(), skipped).toInt())
            return skipped
        }

        private fun count(count: Int) {
            if (done) return
            if (count < 0) {
                done = true
                progress?.finished(read)
                return
            }
            read += count.toLong()
            val now = System.nanoTime()
            if (now - reported >= 100000000L || total > 0 && read >= total) {
                reported = now
                progress?.update(read, total)
            }
        }
    }
}
