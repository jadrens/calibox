package dev.calibox.android.app

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.SecureRandom

/** RFC 5389 binding requests, sent like any app's UDP: through TUN or the VPN when they are on. */
object Stun {
    class Server(val name: String, val host: String, val port: Int)

    class Result(val server: Server, val mapped: InetSocketAddress?, val millis: Long, val error: String?) {
        /** Country code of the mapped address, from the core's GeoIP data. */
        var country: String? = null
    }

    val SERVERS = listOf(
        Server("Google", "stun.l.google.com", 19302),
        Server("Cloudflare", "stun.cloudflare.com", 3478),
        Server("Bilibili", "stun.chat.bilibili.com", 3478),
    )


    fun parseServer(spec: String?): Server {
        val raw = spec?.trim().orEmpty()
        if (raw.isEmpty()) return SERVERS.first()
        SERVERS.firstOrNull {
            it.name.equals(raw, ignoreCase = true) || "${it.host}:${it.port}".equals(raw, ignoreCase = true)
        }?.let { return it }
        val cleaned = raw.removePrefix("stun://").removePrefix("stun:").trim()
        val colon = cleaned.lastIndexOf(':')
        val host: String
        val port: Int
        if (colon > 0 && cleaned.indexOf(']') < colon) {
            host = cleaned.substring(0, colon).trim().removeSurrounding("[", "]")
            port = cleaned.substring(colon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 3478
        } else {
            host = cleaned.removeSurrounding("[", "]")
            port = 3478
        }
        if (host.isEmpty()) return SERVERS.first()
        return Server(host, host, port)
    }

    fun probe(server: Server): Result = probeAll(listOf(server)).first()

    private const val MAGIC = 0x2112A442
    private const val WAIT_MILLIS = 3000L
    private val random = SecureRandom()

    /**
     * Asks every server at once from one socket, so the mapped ports can be compared to tell the
     * NAT kind. Unanswered requests are resent each second.
     */
    fun probeAll(servers: List<Server>): List<Result> {
        val results = arrayOfNulls<Result>(servers.size)
        val ids = servers.map { ByteArray(12).also { random.nextBytes(it) } }
        val targets = arrayOfNulls<InetAddress>(servers.size)
        for (i in servers.indices) {
            try {
                targets[i] = InetAddress.getAllByName(servers[i].host).let { all ->
                    all.firstOrNull { it is Inet4Address } ?: all.first()
                }
            } catch (e: IOException) {
                results[i] = Result(servers[i], null, 0, e.message ?: e.javaClass.simpleName)
            }
        }
        DatagramSocket().use { socket ->
            socket.soTimeout = 200
            val sent = LongArray(servers.size)
            val reply = ByteArray(1024)
            val start = System.nanoTime()
            var round = -1L
            while (results.any { it == null }) {
                val elapsed = (System.nanoTime() - start) / 1_000_000
                if (elapsed >= WAIT_MILLIS) break
                if (elapsed / 1000 != round) {
                    round = elapsed / 1000
                    for (i in servers.indices) {
                        if (results[i] != null) continue
                        val request = ByteBuffer.allocate(20).putShort(0x0001).putShort(0).putInt(MAGIC)
                            .put(ids[i]).array()
                        try {
                            socket.send(DatagramPacket(request, request.size, targets[i], servers[i].port))
                            if (sent[i] == 0L) sent[i] = System.nanoTime()
                        } catch (e: IOException) {
                            results[i] = Result(servers[i], null, 0, e.message ?: e.javaClass.simpleName)
                        }
                    }
                }
                val packet = DatagramPacket(reply, reply.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                for (i in servers.indices) {
                    if (results[i] != null) continue
                    val mapped = parse(reply, packet.length, ids[i]) ?: continue
                    results[i] = Result(servers[i], mapped, (System.nanoTime() - sent[i]) / 1_000_000, null)
                    break
                }
            }
        }
        return servers.indices.map { results[it] ?: Result(servers[it], null, 0, null) }
    }

    /** The mapped address from a binding success response to [id], or null for anything else. */
    internal fun parse(data: ByteArray, length: Int, id: ByteArray): InetSocketAddress? {
        if (length < 20) return null
        val buffer = ByteBuffer.wrap(data, 0, length)
        if (buffer.getShort().toInt() and 0xffff != 0x0101) return null
        val bodyLength = buffer.getShort().toInt() and 0xffff
        if (buffer.getInt() != MAGIC) return null
        for (i in 0 until 12) if (buffer.get() != id[i]) return null
        val end = minOf(length, 20 + bodyLength)
        var plain: InetSocketAddress? = null
        while (buffer.position() + 4 <= end) {
            val type = buffer.getShort().toInt() and 0xffff
            val size = buffer.getShort().toInt() and 0xffff
            val start = buffer.position()
            if (start + size > end) break
            if ((type == 0x0020 || type == 0x0001) && size >= 8) {
                val xor = type == 0x0020
                buffer.get()
                val family = buffer.get().toInt()
                var port = buffer.getShort().toInt() and 0xffff
                val address = ByteArray(if (family == 2) 16 else 4)
                buffer.get(address)
                if (xor) {
                    port = port xor (MAGIC ushr 16)
                    val key = ByteBuffer.allocate(16).putInt(MAGIC).put(id).array()
                    for (i in address.indices) address[i] = (address[i].toInt() xor key[i].toInt()).toByte()
                }
                val found = InetSocketAddress(InetAddress.getByAddress(address), port)
                if (xor) return found
                plain = found
            }
            buffer.position(start + ((size + 3) and 3.inv()))
        }
        return plain
    }
}
