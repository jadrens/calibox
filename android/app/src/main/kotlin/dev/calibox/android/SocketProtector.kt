package dev.calibox.android

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.util.*
import kotlin.concurrent.Volatile

/**
 * Protects outbound core sockets (op 1 + SCM_RIGHTS) and handles host VPN TUN control
 * requests from calibox-core (op 2 = disable VPN, op 3 = enable VPN). Same-UID peers only.
 */
internal class SocketProtector(
    private val service: VpnService,
    private val vpnUp: () -> Boolean,
    private val onTunControl: (Boolean) -> Int = { 0 }
) : Closeable {
    val name: String = "dev.calibox.tsu.protect." + UUID.randomUUID()
    private val server: LocalServerSocket

    @Volatile
    private var closed = false
    private var active: LocalSocket? = null

    init {
        server = LocalServerSocket(name)
        val worker = Thread(Runnable { this.serve() }, "calibox-socket-protector")
        worker.setDaemon(true)
        worker.start()
    }

    private fun serve() {
        while (!closed) {
            try {
                server.accept().use { client ->
                    synchronized(this) {
                        if (closed) return
                        active = client
                    }
                    client.setSoTimeout(3000)
                    if (client.getPeerCredentials().getUid() != Process.myUid()) continue
                    val request = client.getInputStream().read()
                    val descriptors = client.getAncillaryFileDescriptors()
                    val reply: Int
                    try {
                        reply = when (request) {
                            1 -> {
                                if (descriptors != null && descriptors.size == 1) {
                                    // Without the VPN there is nothing to bypass, and protecting fails the socket.
                                    val ok = !vpnUp() || ParcelFileDescriptor.dup(descriptors[0]).use { duplicate ->
                                        service.protect(duplicate.getFd())
                                    }
                                    if (ok) 1 else 0
                                } else {
                                    0
                                }
                            }
                            2 -> onTunControl(false)
                            3 -> onTunControl(true)
                            else -> 0
                        }
                    } finally {
                        if (descriptors != null) {
                            for (descriptor in descriptors) {
                                try {
                                    Os.close(descriptor)
                                } catch (ignored: ErrnoException) {
                                }
                            }
                        }
                    }
                    if (request >= 0) {
                        client.getOutputStream().write(reply)
                    }
                }
            } catch (e: IOException) {
                if (!closed) Log.w("CaliboxVpn", "Socket protection request failed", e)
            } catch (e: RuntimeException) {
                if (!closed) Log.w("CaliboxVpn", "Socket protection request failed", e)
            } finally {
                synchronized(this) { active = null }
            }
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun close() {
        closed = true
        try {
            server.close()
        } finally {
            if (active != null) active!!.close()
        }
    }
}
