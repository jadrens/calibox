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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile

/**
 * Protects outbound core sockets (op 1 + SCM_RIGHTS) and handles host VPN TUN control
 * requests from calibox-core (op 2 = disable VPN, op 3 = enable VPN). Same-UID peers only.
 *
 * Fast-path protect() runs inline; transient failures are offloaded to a bounded retry pool so
 * the accept loop is never stalled while waiting for a TUN rebuild to settle.
 */
internal class SocketProtector(
    private val service: VpnService,
    private val vpnUp: () -> Boolean,
    private val onTunControl: (Boolean) -> Int = { 0 }
) : Closeable {
    val name: String = "dev.calibox.tsu.protect." + UUID.randomUUID()
    private val server: LocalServerSocket
    private val retryThreadCounter = AtomicInteger(1)
    private val retryPool: ThreadPoolExecutor = ThreadPoolExecutor(
        RETRY_THREADS,
        RETRY_THREADS,
        10L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(RETRY_QUEUE_CAPACITY),
        ThreadFactory { runnable ->
            Thread(runnable, "calibox-protect-retry-${retryThreadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    ).apply {
        allowCoreThreadTimeOut(true)
    }

    @Volatile
    private var closed = false
    private var active: LocalSocket? = null
    private val inFlightRetries = Collections.synchronizedSet(HashSet<Closeable>())

    init {
        server = LocalServerSocket(name)
        val worker = Thread(Runnable { this.serve() }, "calibox-socket-protector")
        worker.setDaemon(true)
        worker.start()
    }

    private fun serve() {
        while (!closed) {
            var client: LocalSocket? = null
            var handedOff = false
            try {
                client = server.accept()
                synchronized(this) {
                    if (closed) return
                    active = client
                }
                client.setSoTimeout(3000)
                if (client.getPeerCredentials().getUid() != Process.myUid()) continue
                val request = client.getInputStream().read()
                val descriptors = client.getAncillaryFileDescriptors()
                var reply = 0
                try {
                    when (request) {
                        1 -> {
                            if (descriptors != null && descriptors.size == 1) {
                                if (!vpnUp()) {
                                    reply = 1
                                } else {
                                    val duplicate = ParcelFileDescriptor.dup(descriptors[0])
                                    val targetClient = client
                                    val cleanup = Closeable {
                                        closeQuietly(duplicate)
                                        closeQuietly(targetClient)
                                    }
                                    inFlightRetries.add(cleanup)
                                    val result = SocketProtectRetry.dispatch(
                                        vpnUp = vpnUp,
                                        isClosed = { closed },
                                        protect = { service.protect(duplicate.fd) },
                                        retryExecutor = retryPool,
                                        onRetryComplete = { ok ->
                                            try {
                                                if (!closed) {
                                                    targetClient.getOutputStream().write(if (ok) 1 else 0)
                                                }
                                            } catch (_: IOException) {
                                            } finally {
                                                inFlightRetries.remove(cleanup)
                                                cleanup.close()
                                            }
                                        }
                                    )
                                    when (result) {
                                        SocketProtectRetry.DispatchResult.IMMEDIATE_SUCCESS -> {
                                            inFlightRetries.remove(cleanup)
                                            closeQuietly(duplicate)
                                            reply = 1
                                        }
                                        SocketProtectRetry.DispatchResult.IMMEDIATE_FAILURE -> {
                                            inFlightRetries.remove(cleanup)
                                            closeQuietly(duplicate)
                                            reply = 0
                                        }
                                        SocketProtectRetry.DispatchResult.OFFLOADED_FOR_RETRY -> {
                                            handedOff = true
                                        }
                                    }
                                }
                            } else {
                                reply = 0
                            }
                        }
                        2 -> reply = onTunControl(false)
                        3 -> reply = onTunControl(true)
                        else -> reply = 0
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
                if (!handedOff && request >= 0) {
                    client.getOutputStream().write(reply)
                }
            } catch (e: IOException) {
                if (!closed) Log.w("CaliboxVpn", "Socket protection request failed", e)
            } catch (e: RuntimeException) {
                if (!closed) Log.w("CaliboxVpn", "Socket protection request failed", e)
            } finally {
                synchronized(this) {
                    if (active === client) active = null
                }
                if (!handedOff) closeQuietly(client)
            }
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun close() {
        closed = true
        retryPool.shutdownNow()
        val remaining = synchronized(inFlightRetries) {
            val copy = ArrayList<Closeable>(inFlightRetries)
            inFlightRetries.clear()
            copy
        }
        for (resource in remaining) {
            closeQuietly(resource)
        }
        try {
            server.close()
        } finally {
            closeQuietly(active)
            active = null
        }
    }

    companion object {
        private const val RETRY_THREADS = 4
        private const val RETRY_QUEUE_CAPACITY = 4

        private fun closeQuietly(resource: Closeable?) {
            if (resource == null) return
            try {
                resource.close()
            } catch (_: IOException) {
            }
        }
    }
}
