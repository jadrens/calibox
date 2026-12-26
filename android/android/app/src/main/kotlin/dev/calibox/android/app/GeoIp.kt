package dev.calibox.android.app

import android.content.Context
import dev.calibox.android.VpnCore
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Country lookups in the core's own GeoIP.dat (a v2ray GeoIPList protobuf), so the answer matches
 * what GEOIP rules would decide. Only two-letter country entries count; the longest prefix wins.
 */
object GeoIp {
    fun countries(context: Context, addresses: Collection<InetAddress>): Map<InetAddress, String> {
        if (addresses.isEmpty()) return emptyMap()
        val data = load(context) ?: return emptyMap()
        val targets = addresses.distinct().map { it to it.address }
        val best = HashMap<InetAddress, Pair<String, Int>>()
        while (data.hasRemaining()) {
            val key = varint(data).toInt()
            if (key != (1 shl 3 or 2)) {
                skip(data, key and 7)
                continue
            }
            val end = varint(data).toInt() + data.position()
            val code = code(data, end)
            if (code != null) {
                while (data.position() < end) {
                    val field = varint(data).toInt()
                    if (field != (2 shl 3 or 2)) {
                        skip(data, field and 7)
                        continue
                    }
                    val cidrEnd = varint(data).toInt() + data.position()
                    var ip: ByteArray? = null
                    var prefix = 0
                    while (data.position() < cidrEnd) {
                        val inner = varint(data).toInt()
                        when (inner) {
                            1 shl 3 or 2 -> ip = ByteArray(varint(data).toInt()).also { data.get(it) }
                            2 shl 3 -> prefix = varint(data).toInt()
                            else -> skip(data, inner and 7)
                        }
                    }
                    val net = ip ?: continue
                    for ((address, bytes) in targets) {
                        if (bytes.size != net.size || !matches(bytes, net, prefix)) continue
                        if ((best[address]?.second ?: -1) < prefix) best[address] = code to prefix
                    }
                }
            }
            data.position(end)
        }
        return best.mapValues { it.value.first }
    }

    /** The regional-indicator flag for a country code such as "CN". */
    fun flag(code: String): String = String(
        code.uppercase().map { Character.toChars(0x1F1E6 + (it - 'A')) }.flatMap { it.toList() }.toCharArray()
    )

    private fun load(context: Context): ByteBuffer? {
        val file = File(VpnCore.workDir(context), "GeoIP.dat")
        if (file.isFile()) {
            RandomAccessFile(file, "r").use {
                return it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
            }
        }
        return try {
            ByteBuffer.wrap(context.assets.open("payload/GeoIP.dat").use { it.readBytes() })
        } catch (e: java.io.IOException) {
            null
        }
    }

    /** The entry's country code when it is a plain two-letter one, null for categories and reverse matches. */
    private fun code(entry: ByteBuffer, end: Int): String? {
        val start = entry.position()
        try {
            return readCode(entry, end)
        } finally {
            entry.position(start)
        }
    }

    private fun readCode(entry: ByteBuffer, end: Int): String? {
        var code: String? = null
        while (entry.position() < end) {
            val key = varint(entry).toInt()
            when (key) {
                1 shl 3 or 2 -> {
                    val bytes = ByteArray(varint(entry).toInt()).also { entry.get(it) }
                    code = String(bytes, Charsets.US_ASCII)
                }
                3 shl 3 -> if (varint(entry) != 0L) return null
                else -> skip(entry, key and 7)
            }
        }
        return code?.takeIf { it.length == 2 && it.all { c -> c.isLetter() } }?.uppercase()
    }

    private fun matches(address: ByteArray, net: ByteArray, prefix: Int): Boolean {
        val full = prefix / 8
        for (i in 0 until full) if (address[i] != net[i]) return false
        val rest = prefix % 8
        if (rest == 0) return true
        val mask = (0xff shl (8 - rest)) and 0xff
        return (address[full].toInt() and mask) == (net[full].toInt() and mask)
    }

    private fun varint(data: ByteBuffer): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = data.get().toInt()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    private fun skip(data: ByteBuffer, wire: Int) {
        when (wire) {
            0 -> varint(data)
            1 -> data.position(data.position() + 8)
            2 -> {
                val length = varint(data).toInt()
                data.position(data.position() + length)
            }
            5 -> data.position(data.position() + 4)
            else -> throw IllegalStateException("wire type $wire")
        }
    }
}
