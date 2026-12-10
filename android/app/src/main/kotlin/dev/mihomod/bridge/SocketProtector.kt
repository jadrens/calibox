package dev.mihomod.bridge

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

/** Protects only outbound core sockets; same-UID SCM_RIGHTS peers, one acknowledged FD per call.  */
internal class SocketProtector(private val service: VpnService, private val vpnUp: () -> Boolean) : Closeable {
    val name: String = "com.calimoe.calibox.protect." + UUID.randomUUID()
    private val server: LocalServerSocket

    @Volatile
    private var closed = false
    private var active: LocalSocket? = null

    init {
        server = LocalServerSocket(name)
        val worker = Thread(Runnable { this.serve() }, "mihomo-socket-protector")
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
                    var protectedSocket = false
                    if (descriptors != null) {
                        try {
                            if (request == 1 && descriptors.size == 1) {
                                // Without the VPN there is nothing to bypass, and protecting fails the socket.
                                protectedSocket = !vpnUp() || ParcelFileDescriptor.dup(descriptors[0]).use { duplicate ->
                                    service.protect(duplicate.getFd())
                                }
                            }
                        } finally {
                            for (descriptor in descriptors) {
                                try {
                                    Os.close(descriptor)
                                } catch (ignored: ErrnoException) {
                                }
                            }
                        }
                    }
                    client.getOutputStream().write(if (protectedSocket) 1 else 0)
                }
            } catch (e: IOException) {
                if (!closed) Log.w("MihomoVpn", "Socket protection request failed", e)
            } catch (e: RuntimeException) {
                if (!closed) Log.w("MihomoVpn", "Socket protection request failed", e)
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
