package dev.calibox.android

import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.VpnService
import android.os.Build
import android.os.Process
import android.system.OsConstants
import android.util.Log
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile

/** Resolves socket UID and Android package names over SCM-free same-UID abstract Unix socket. */
internal class OwnerResolver(
    private val service: VpnService,
    private val vpnUp: () -> Boolean,
) : Closeable {
    val name: String = "dev.calibox.tsu.owner." + UUID.randomUUID()
    private val server: LocalServerSocket = LocalServerSocket(name)
    private val connectivity: ConnectivityManager? =
        service.getSystemService(ConnectivityManager::class.java)
    private val activeSockets = HashSet<LocalSocket>()
    private val cache = ConcurrentHashMap<Int, CacheEntry>()

    @Volatile
    private var closed = false

    private val threadCounter = AtomicInteger(1)
    private val executor = Executors.newFixedThreadPool(
        MAX_WORKERS,
        ThreadFactory { runnable ->
            Thread(runnable, "calibox-owner-worker-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        },
    )

    private data class CacheEntry(val value: String?, val expiresAtMs: Long)

    init {
        val acceptor = Thread({ acceptLoop() }, "calibox-owner-acceptor")
        acceptor.isDaemon = true
        acceptor.start()
    }

    private fun acceptLoop() {
        while (!closed) {
            try {
                val client = server.accept()
                var accepted = false
                try {
                    if (closed || client.peerCredentials.uid != Process.myUid()) {
                        closeQuietly(client)
                        continue
                    }
                    client.soTimeout = IDLE_TIMEOUT_MS
                    synchronized(activeSockets) {
                        if (closed) {
                            closeQuietly(client)
                            continue
                        }
                        activeSockets.add(client)
                    }
                    executor.execute { handleClient(client) }
                    accepted = true
                } catch (e: RejectedExecutionException) {
                    if (!closed) Log.w(TAG, "Owner resolver busy, dropping connection", e)
                } catch (e: IOException) {
                    if (!closed) Log.w(TAG, "Owner resolver client setup failed", e)
                } catch (e: RuntimeException) {
                    if (!closed) Log.w(TAG, "Owner resolver client setup failed", e)
                } finally {
                    if (!accepted) {
                        removeAndClose(client)
                    }
                }
            } catch (e: IOException) {
                if (!closed) Log.w(TAG, "Owner resolver accept failed", e)
            } catch (e: RuntimeException) {
                if (!closed) Log.w(TAG, "Owner resolver accept failed", e)
            }
        }
    }

    private fun handleClient(client: LocalSocket) {
        try {
            val input = DataInputStream(client.inputStream)
            val output = client.outputStream
            while (!closed) {
                val op = input.read()
                if (op < 0) break
                when (op) {
                    OP_RESOLVE_CONNECTION -> {
                        val inspectProcess = input.readUnsignedByte() != 0
                        val proto = input.readUnsignedByte()
                        val src = readAddress(input) ?: break
                        val dst = readAddress(input)
                        val resolved = resolveConnection(proto, src, dst, inspectProcess)
                        if (resolved == null) {
                            output.write(0)
                        } else {
                            writeFound(output, resolved.first, resolved.second)
                        }
                        output.flush()
                    }
                    OP_RESOLVE_PACKAGE_BY_UID -> {
                        val uid = input.readInt()
                        if (uid < 0) {
                            output.write(0)
                        } else {
                            val pkg = resolvePackage(uid)
                            if (pkg == null) {
                                output.write(0)
                            } else {
                                writeFound(output, uid, pkg)
                            }
                        }
                        output.flush()
                    }
                    OP_RESOLVE_FOLDER_BY_UID -> {
                        val uid = input.readInt()
                        val folder = resolvePackage(uid)?.let(::resolveFolder)
                        if (folder == null) {
                            output.write(0)
                        } else {
                            writeFound(output, uid, folder)
                        }
                        output.flush()
                    }
                    else -> break
                }
            }
        } catch (_: EOFException) {
            // Peer closed or EOF mid-frame.
        } catch (e: IOException) {
            if (!closed) Log.d(TAG, "Owner resolver client ended: ${e.message}")
        } catch (e: RuntimeException) {
            if (!closed) Log.w(TAG, "Owner resolver request failed", e)
        } finally {
            removeAndClose(client)
        }
    }

    private fun readAddress(input: DataInputStream): Endpoint? {
        val family = input.readUnsignedByte()
        if (family == 0) return null
        val len = when (family) {
            4 -> 4
            6 -> 16
            else -> throw IOException("Unsupported address family: $family")
        }
        val raw = ByteArray(len)
        input.readFully(raw)
        val port = input.readUnsignedShort()
        val addr = InetAddress.getByAddress(raw)
        return Endpoint(family, InetSocketAddress(addr, port))
    }

    private data class Endpoint(val family: Int, val addr: InetSocketAddress)

    private fun resolveConnection(
        proto: Int,
        src: Endpoint,
        dst: Endpoint?,
        inspectProcess: Boolean,
    ): Pair<Int, String?>? {
        if (dst == null || !vpnUp() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null
        }
        if (proto != OsConstants.IPPROTO_TCP && proto != OsConstants.IPPROTO_UDP) {
            return null
        }
        val cm = connectivity ?: return null
        var uid = queryConnectionUid(cm, proto, src.addr, dst.addr)
        if (uid < 0 && proto == OsConstants.IPPROTO_UDP) {
            val wildcard = InetSocketAddress(
                InetAddress.getByAddress(ByteArray(if (src.family == 4) 4 else 16)),
                0,
            )
            uid = queryConnectionUid(cm, proto, src.addr, wildcard)
        }
        if (uid < 0) return null
        val pkg = if (inspectProcess) resolvePackage(uid) else null
        return uid to pkg
    }

    private fun queryConnectionUid(
        cm: ConnectivityManager,
        proto: Int,
        local: InetSocketAddress,
        remote: InetSocketAddress,
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Process.INVALID_UID
        return try {
            cm.getConnectionOwnerUid(proto, local, remote)
        } catch (_: SecurityException) {
            Process.INVALID_UID
        } catch (_: IllegalArgumentException) {
            Process.INVALID_UID
        } catch (_: RuntimeException) {
            Process.INVALID_UID
        }
    }

    private fun resolvePackage(uid: Int): String? {
        if (uid < 0) return null
        val now = System.currentTimeMillis()
        cache[uid]?.let { entry ->
            if (now < entry.expiresAtMs) return entry.value
        }

        val resolved = resolvePackageUncached(uid)
        if (cache.size >= MAX_CACHE_ENTRIES) {
            cache.entries.removeIf { it.value.expiresAtMs <= now }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.clear()
            }
        }
        val ttl = if (resolved != null) CACHE_HIT_TTL_MS else CACHE_MISS_TTL_MS
        cache[uid] = CacheEntry(resolved, now + ttl)
        return resolved
    }

    /** The folder with the APK files of an app, where the core looks for its native libraries. */
    private fun resolveFolder(pkg: String): String? = try {
        service.packageManager.getApplicationInfo(pkg, 0).sourceDir
            ?.let { File(it).parent }
            ?.takeIf { it.toByteArray(StandardCharsets.UTF_8).size <= MAX_PACKAGE_BYTES }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun resolvePackageUncached(uid: Int): String? {
        val pm = service.packageManager
        lookupPackagesForUid(pm, uid)?.let { return it }
        if (uid >= USER_UID_STRIDE) {
            lookupPackagesForUid(pm, uid % USER_UID_STRIDE)?.let { return it }
        }
        pm.getNameForUid(uid)?.substringBefore(':')?.takeIf { it.isNotEmpty() }?.let { return it }
        if (uid >= USER_UID_STRIDE) {
            pm.getNameForUid(uid % USER_UID_STRIDE)?.substringBefore(':')?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return when (uid) {
            0 -> "root"
            1000 -> "android.uid.system"
            2000 -> "com.android.shell"
            else -> null
        }
    }

    private fun lookupPackagesForUid(pm: android.content.pm.PackageManager, uid: Int): String? {
        val pkgs = pm.getPackagesForUid(uid)?.filter { it.isNotBlank() }
        if (pkgs.isNullOrEmpty()) return null
        if (pkgs.size == 1) return pkgs[0]
        if (uid % USER_UID_STRIDE < Process.FIRST_APPLICATION_UID) {
            pm.getNameForUid(uid)?.substringBefore(':')?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return pkgs.sorted().first()
    }

    private fun writeFound(output: java.io.OutputStream, uid: Int, pkg: String?) {
        val utf8 = clampUtf8(pkg?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0))
        val frame = ByteArray(7 + utf8.size)
        frame[0] = 1
        frame[1] = (uid ushr 24).toByte()
        frame[2] = (uid ushr 16).toByte()
        frame[3] = (uid ushr 8).toByte()
        frame[4] = uid.toByte()
        frame[5] = (utf8.size ushr 8).toByte()
        frame[6] = utf8.size.toByte()
        if (utf8.isNotEmpty()) {
            System.arraycopy(utf8, 0, frame, 7, utf8.size)
        }
        output.write(frame)
    }

    private fun clampUtf8(bytes: ByteArray): ByteArray {
        if (bytes.size <= MAX_PACKAGE_BYTES) return bytes
        var end = MAX_PACKAGE_BYTES
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return bytes.copyOf(end)
    }

    private fun removeAndClose(client: LocalSocket) {
        synchronized(activeSockets) {
            activeSockets.remove(client)
        }
        closeQuietly(client)
    }

    private fun closeQuietly(socket: LocalSocket) {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    fun clearCache() {
        cache.clear()
    }

    @Synchronized
    override fun close() {
        closed = true
        try {
            server.close()
        } catch (_: IOException) {
        }
        val toClose: List<LocalSocket>
        synchronized(activeSockets) {
            toClose = activeSockets.toList()
            activeSockets.clear()
        }
        for (socket in toClose) {
            closeQuietly(socket)
        }
        executor.shutdownNow()
    }

    companion object {
        private const val TAG = "CaliboxOwner"
        private const val OP_RESOLVE_CONNECTION = 1
        private const val OP_RESOLVE_PACKAGE_BY_UID = 2
        private const val OP_RESOLVE_FOLDER_BY_UID = 3
        private const val MAX_WORKERS = 4
        private const val IDLE_TIMEOUT_MS = 30_000
        private const val MAX_PACKAGE_BYTES = 512
        private const val MAX_CACHE_ENTRIES = 2048
        private const val CACHE_HIT_TTL_MS = 30_000L
        private const val CACHE_MISS_TTL_MS = 5_000L
        private const val USER_UID_STRIDE = 100_000
    }
}
