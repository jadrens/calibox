package dev.calibox.android

import java.math.BigInteger
import java.net.InetAddress

/** CIDR arithmetic for VpnService routes, which before Android 13 can only be added, not excluded.  */
internal object Routes {
    class Prefix(val address: String, val length: Int) {
        override fun toString(): String = "$address/$length"
    }

    /** Private, link-local, carrier-grade NAT and multicast ranges: the LAN the bypass leaves alone.  */
    val LOCAL4 = listOf("10.0.0.0/8", "100.64.0.0/10", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/3")
    val LOCAL6 = listOf("fc00::/7", "fe80::/10", "ff00::/8")

    /** The smallest set of prefixes covering the whole address family except `excluded`.  */
    fun complement(excluded: List<String>, ipv6: Boolean): List<Prefix> {
        val bits = if (ipv6) 128 else 32
        val ranges = excluded.map { parse(it, bits) }
        val result = ArrayList<Prefix>()
        cover(BigInteger.ZERO, 0, bits, ranges, result)
        return result
    }

    /** The prefix holding an address, with the host bits cleared as VpnService routes require.  */
    fun network(address: String, length: Int): Prefix {
        val bits = if (address.contains(':')) 128 else 32
        return Prefix(format(parse("$address/$length", bits).start, bits), length)
    }

    private class Range(val start: BigInteger, val end: BigInteger)

    private fun parse(cidr: String, bits: Int): Range {
        val slash = cidr.indexOf('/')
        val bytes = InetAddress.getByName(cidr.substring(0, slash)).address
        require(bytes.size * 8 == bits) { "wrong address family: $cidr" }
        val length = cidr.substring(slash + 1).toInt()
        val size = BigInteger.ONE.shiftLeft(bits - length)
        val start = BigInteger(1, bytes).andNot(size - BigInteger.ONE)
        return Range(start, start + size - BigInteger.ONE)
    }

    private fun cover(start: BigInteger, length: Int, bits: Int, excluded: List<Range>, out: MutableList<Prefix>) {
        val end = start + BigInteger.ONE.shiftLeft(bits - length) - BigInteger.ONE
        if (excluded.any { it.start <= start && end <= it.end }) return
        if (excluded.none { it.start <= end && start <= it.end }) {
            out.add(Prefix(format(start, bits), length))
            return
        }
        val half = BigInteger.ONE.shiftLeft(bits - length - 1)
        cover(start, length + 1, bits, excluded, out)
        cover(start + half, length + 1, bits, excluded, out)
    }

    private fun format(value: BigInteger, bits: Int): String {
        val raw = value.toByteArray()
        val bytes = ByteArray(bits / 8)
        val copy = minOf(raw.size, bytes.size)
        System.arraycopy(raw, raw.size - copy, bytes, bytes.size - copy, copy)
        return InetAddress.getByAddress(bytes).hostAddress!!
    }
}
