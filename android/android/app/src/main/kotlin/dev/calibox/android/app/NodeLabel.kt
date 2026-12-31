package dev.calibox.android.app

/** How a node card names the protocol, the transport and the traffic level of a node. */
internal object NodeLabel {
    /** Short names for the transports of the core whose own name is too long for a card. */
    private val TRANSPORTS = mapOf(
        "adtp-udp" to "Audp",
        "adtp-udp-obfs" to "Aobfs",
        "adtp-udp-quic" to "Aquic",
        "adtp-ftcp" to "AFtcp",
        "adtp-ftcp-tls" to "AFtls",
        "tcp-plug-obfs" to "obfs",
        "ws-plug-v2ray" to "v2ray",
        "tcp-plug-sip003" to "sip003",
        // Tsubasa: the transport with its look. Over Fake-TCP, both looks are TLS.
        "udp-quic" to "quic",
        "faketcp" to "Ftcp",
        "faketcp-tls" to "Ftls",
        "faketcp-quic" to "Ftls"
    )

    /** Such as `VLESS AFtls`. Older cores send no transport. */
    fun type(type: String, transport: String): String =
        if (transport.isEmpty()) type else type + " " + (TRANSPORTS[transport] ?: transport)

    /** `L3`, `L4UT` or `L4T`. Older cores only send whether there is UDP. */
    fun layer(layer: String, udp: Boolean): String = when {
        layer.isNotEmpty() -> layer.uppercase()
        udp -> "UDP"
        else -> ""
    }
}
