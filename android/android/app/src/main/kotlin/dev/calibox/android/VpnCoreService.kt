package dev.calibox.android

import android.app.Notification
import android.app.Notification.BigTextStyle
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.NameNotFoundException
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.*
import java.lang.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import dev.calibox.android.app.MainActivity
import dev.calibox.android.app.ServiceWidget
import java.io.FileDescriptor
import java.io.IOException
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.BooleanSupplier
import kotlin.concurrent.Volatile

/**
 * VPN mode: runs the bundled kernel as a child process with a TUN from VpnService, standing in
 * for caliboxd on devices without root. StatusService shares its notification id and receives
 * refreshed controller metadata on each kernel launch.
 *
 * The app stays inside the VPN so system-stack TCP replies reach the TUN. The core passes
 * only outbound sockets to SocketProtector before connecting them to the real network.
 */
class VpnCoreService : VpnService() {
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var aliveLock: java.nio.channels.FileLock? = null
    private var aliveChannel: java.nio.channels.FileChannel? = null
    private var aliveRaf: java.io.RandomAccessFile? = null
    private var tun: ParcelFileDescriptor? = null
    private var kernel: Process? = null
    private var kernelPid = 0
    private var supervisor: Thread? = null
    private var protector: SocketProtector? = null
    private var ownerResolver: OwnerResolver? = null
    private var activeController: VpnCore.ControllerInfo? = null
    private var allPhysicalCallback: ConnectivityManager.NetworkCallback? = null
    private var defaultPhysicalCallback: ConnectivityManager.NetworkCallback? = null
    private var networkTracker: UnderlyingNetworkTracker? = null
    private val knownPhysicalNetworks = HashMap<Long, Network>()
    private var netNotifyThread: HandlerThread? = null
    private var netNotifyHandler: Handler? = null
    private val dispatchNetChanged = Runnable { notifyCoreNetworkChanged() }
    private val applyOfflineUnderlying = Runnable { onOfflineDebounceFired() }
    private val dozePolicy = DozePolicy()
    private var dozeReceiverRegistered = false
    private val dozeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED) return
            val nowIdle = getSystemService(PowerManager::class.java)?.isDeviceIdleMode ?: false
            val handler: Handler?
            val shouldRecover: Boolean
            synchronized(lock) {
                val coreReady = !stopping && kernel != null && activeController != null && VpnCore.ready(this@VpnCoreService)
                val transition = dozePolicy.onDeviceIdleChanged(nowIdle, SystemClock.elapsedRealtime(), coreReady)
                shouldRecover = transition.triggerNetworkRecovery
                handler = netNotifyHandler
            }
            if (shouldRecover) {
                if (handler != null) {
                    handler.post(dispatchNetChanged)
                } else {
                    Thread({ notifyCoreNetworkChanged() }, "calibox-doze-recover").apply { isDaemon = true }.start()
                }
            }
        }
    }
    private var restartRequested = false
    private var startAfterStop = false

    /** Whether the VPN is wanted; off, the core runs without a TUN as a plain proxy.  */
    private var tunWanted = true
    private var pendingCoreTunWanted: Boolean? = null
    private val deferredCoreTun = Runnable {
        val wanted: Boolean = synchronized(lock) {
            val target = pendingCoreTunWanted ?: return@Runnable
            pendingCoreTunWanted = null
            if (stopping || supervisor == null) return@Runnable
            target
        }
        requestTun(wanted)
    }

    @Volatile
    private var stopping = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Lang.wrap(base))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val currentlyRunning: Boolean
        val currentlyTun: Boolean
        synchronized(lock) {
            currentlyRunning = supervisor != null && !stopping
            currentlyTun = tunWanted
        }
        val vpnMode = VpnCore.vpnMode(this)
        val decision = VpnLifecyclePolicy.decideStartCommand(
            action = intent?.action,
            hasIntent = intent != null,
            extraTun = intent?.getBooleanExtra(EXTRA_TUN, true) ?: true,
            vpnMode = vpnMode,
            desiredRunning = if (intent?.action == VpnLifecyclePolicy.ACTION_RESTORE && !VpnCore.vpnBootStart(this))
                false else VpnCore.vpnDesired(this),
            vpnPermissionGranted = vpnMode && intent?.action != VpnLifecyclePolicy.ACTION_STANDBY &&
                intent?.action != ACTION_STOP && VpnService.prepare(this) == null,
            currentlyRunning = currentlyRunning,
            currentlyTunWanted = currentlyTun
        )
        decision.desiredStateUpdate?.let { VpnCore.setVpnDesired(this, it) }

        return when (decision.action) {
            VpnLifecyclePolicy.ServiceAction.RESTART_KERNEL -> {
                synchronized(lock) {
                    pendingCoreTunWanted = null
                    main.removeCallbacks(deferredCoreTun)
                    if (supervisor == null) {
                        stopIdle(startId)
                        return START_NOT_STICKY
                    } else if (!stopping && !restartRequested) {
                        // Also while starting or between kernels: the supervisor picks it up.
                        restartRequested = true
                        VpnCore.clearReady(this)
                        if (kernel != null) Companion.terminate(kernel!!, kernelPid)
                    }
                }
                if (decision.sticky) START_STICKY else START_NOT_STICKY
            }

            VpnLifecyclePolicy.ServiceAction.STOP_SERVICE -> {
                if (intent?.action == ACTION_STOP) {
                    requestStop()
                } else {
                    val idle = synchronized(lock) { supervisor == null }
                    if (idle) stopIdle(startId)
                }
                START_NOT_STICKY
            }

            VpnLifecyclePolicy.ServiceAction.START_OR_SWITCH_TUN -> {
                if (intent?.action == VpnLifecyclePolicy.ACTION_STANDBY && currentlyRunning) {
                    return if (decision.sticky) START_STICKY else START_NOT_STICKY
                }
                val wanted = decision.tunWanted ?: true
                if (requestTun(wanted)) {
                    if (decision.sticky) START_STICKY else START_NOT_STICKY
                } else if (begin()) {
                    if (decision.sticky) START_STICKY else START_NOT_STICKY
                } else {
                    stopSelf(startId)
                    START_NOT_STICKY
                }
            }
        }
    }

    /** Switches a running service's VPN on or off; false when the service has to begin first.  */
    private fun requestTun(wanted: Boolean): Boolean {
        synchronized(lock) {
            pendingCoreTunWanted = null
            main.removeCallbacks(deferredCoreTun)
            if (supervisor == null) {
                tunWanted = wanted
                return false
            }
            if (stopping) {
                startAfterStop = true
                tunWanted = wanted
            } else if (tunWanted != wanted) {
                tunWanted = wanted
                if (!restartRequested) {
                    // calibox-core takes its TUN descriptor at startup and swaps via VpnCoreService.
                    restartRequested = true
                    VpnCore.clearReady(this)
                    if (kernel != null) Companion.terminate(kernel!!, kernelPid)
                }
            }
            return true
        }
    }

    /**
     * Handles PATCH /configs {"tun":{"enable":wanted}} forwarded from calibox-core over
     * CALIBOX_PROTECT_SOCKET. Defers the child restart by 120 ms so HTTP 204 flushes cleanly.
     * Returns 1 = accepted, 2 = VPN permission required, 0 = service unavailable.
     */
    private fun handleCoreTunRequest(wanted: Boolean): Int {
        if (wanted && VpnService.prepare(this) != null) {
            VpnCore.setVpnDesired(this, false)
            return 2
        }
        synchronized(lock) {
            if (stopping || supervisor == null) return 0
            VpnCore.setVpnDesired(this, wanted)
            if (pendingCoreTunWanted == null && tunWanted == wanted && (tun != null) == wanted && !restartRequested) {
                return 1
            }
            pendingCoreTunWanted = wanted
            main.removeCallbacks(deferredCoreTun)
            main.postDelayed(deferredCoreTun, 120L)
            return 1
        }
    }

    private fun enterForeground(): Boolean {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    StatusService.NOTIFICATION_ID,
                    startingNotification()!!,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(StatusService.NOTIFICATION_ID, startingNotification())
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "foreground start denied", e)
            return false
        } catch (e: IllegalStateException) {
            Log.w(TAG, "foreground start blocked by system policy", e)
            return false
        }
        return true
    }

    /** Android kills the app if a service started for the foreground stops without having been there. */
    private fun stopIdle(startId: Int) {
        if (enterForeground()) stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun begin(): Boolean {
        synchronized(lock) {
            if (!enterForeground()) return false
            getSystemService<NotificationManager?>(NotificationManager::class.java)!!
                .cancel(StatusService.NOTIFICATION_ID + 1)
            stopping = false
            instance = this
            val initialIdle = getSystemService(PowerManager::class.java)?.isDeviceIdleMode ?: false
            dozePolicy.onDeviceIdleChanged(initialIdle, SystemClock.elapsedRealtime(), coreReady = false)
            if (!dozeReceiverRegistered) {
                val filter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(dozeReceiver, filter, RECEIVER_NOT_EXPORTED)
                else registerReceiver(dozeReceiver, filter)
                dozeReceiverRegistered = true
            }
            supervisor = Thread(Runnable { this.supervise() }, "calibox-vpn-core")
            startStatusService()
            supervisor!!.start()
            return true
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (MemoryTrimPolicy.plan(level).clearOwnerCache) {
            synchronized(lock) { ownerResolver }?.clearCache()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        synchronized(lock) { ownerResolver }?.clearCache()
    }

    override fun onRevoke() {
        // Another VPN took over or the user disconnected this one: never auto-restart VPN.
        VpnCore.setVpnDesired(this, false)
        main.post(Runnable { requestTun(false) })
    }

    override fun onDestroy() {
        shutdown(false)
        super.onDestroy()
    }

    /**
     * The status notification. Started here, while the start is still user initiated, because
     * Android 12+ refuses foreground services started later from the background. Its panel.json
     * is refreshed by launch() before the core starts answering requests.
     */
    private fun startStatusService() {
        try {
            startForegroundService(Intent(this, StatusService::class.java))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "status notification unavailable", e)
        }
    }

    private fun startingNotification(detail: String? = null, progress: GeoDownload? = null): Notification? {
        StatusService.createChannel(this)
        val open = PendingIntent.getActivity(
            this, 3,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, StatusService.CHANNEL)
            .setSmallIcon(R.drawable.ic_calibox_status)
            .setContentTitle(getString(R.string.app_name) + " · " + getString(R.string.vpn_notif_starting))
            .setContentText(detail)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (progress != null) {
            val permille = progress.permille()
            builder.setProgress(1000, permille ?: 0, permille == null)
        }
        return builder.build()
    }

    private fun showDownload(progress: GeoDownload?) {
        synchronized(lock) {
            if (!activeWorker()) return
            getSystemService<NotificationManager?>(NotificationManager::class.java)!!
                .notify(StatusService.NOTIFICATION_ID, startingNotification(progress?.text(), progress))
        }
    }

    /**
     * Owns the kernel for the life of the service. The kernel is started from this thread on
     * purpose: the launcher's parent-death signal fires when the thread that forked it ends,
     * so the kernel can never outlive the service that holds its TUN.
     */
    private fun supervise() {
        val crashes: MutableList<Long> = ArrayList<Long>()
        var error: String? = null
        try {
            synchronized(lock) {
                if (!activeWorker()) return
                VpnCore.clearReady(this)
                VpnCore.setLastError(this, null)
            }
            bindAliveLock()
            ServiceWidget.refresh(this)
            if (!activeWorker()) return
            prepare()
            while (activeWorker()) {
                // Settings changed: per-app routing lives in the VPN itself, not the kernel.
                if (takeRestart()) {
                    crashes.clear()
                    applyTun()
                }
                if (!activeWorker()) break
                val started = SystemClock.elapsedRealtime()
                val process: Process
                val answered: Boolean
                try {
                    val withTun = synchronized(lock) { tun != null }
                    val controller = try {
                        GeoDownload.listener = { progress -> showDownload(progress) }
                        VpnCore.writeLaunchConfig(this, withTun)
                    } finally {
                        GeoDownload.listener = null
                    }
                    val logFile = VpnCore.log(this)
                    val logOffset = if (logFile.isFile()) logFile.length() else 0L
                    process = launch(controller, withTun)
                    answered = waitForApi(process, controller, withTun, logOffset)
                } catch (e: IOException) {
                    // A restart that killed the kernel mid-launch is not a failure.
                    if (restartPending()) continue
                    throw e
                }
                synchronized(lock) {
                    if (answered && activeWorker() && !restartRequested && process.isAlive()) VpnCore.markReady(this)
                }
                var exited = false
                while (!exited) {
                    val waitMs = synchronized(lock) { dozePolicy.logRotateWaitMs() }
                    exited = process.waitFor(waitMs, TimeUnit.MILLISECONDS)
                    if (!exited && synchronized(lock) { dozePolicy.shouldRotateLog() }) {
                        try {
                            VpnCore.rotateLog(this)
                        } catch (e: IOException) {
                            Log.w(TAG, "rotating the log failed", e)
                        }
                    }
                }
                val code = process.exitValue()
                if (!activeWorker()) break
                if (restartPending()) continue
                synchronized(lock) {
                    VpnCore.clearReady(this)
                    kernel = null
                    kernelPid = 0
                }
                Log.w(TAG, "kernel exited with " + code)
                val now = SystemClock.elapsedRealtime()
                // A kernel that never answered will not do better on the next try.
                if (VpnLifecyclePolicy.recordCrashAndTripCircuitBreaker(
                        crashes, now, started, answered, CRASH_LIMIT, CRASH_WINDOW_MS
                    )
                ) {
                    VpnCore.setVpnDesired(this, false)
                    throw IOException(
                        getString(
                            R.string.vpn_kernel_exited,
                            VpnCore.tail(readLog(), 4)
                        )
                    )
                }
                // Same TUN, new kernel: apps keep their VPN while the kernel comes back.
                Thread.sleep(1000)
            }
        } catch (ignored: InterruptedException) {
        } catch (e: Exception) {
            if (activeWorker()) {
                Log.e(TAG, "VPN mode failed", e)
                error = if (e.message == null) e.toString() else e.message
            }
        } finally {
            val remaining: Process?
            val pid: Int
            synchronized(lock) {
                remaining = if (supervisor === Thread.currentThread()) kernel else null
                pid = kernelPid
            }
            if (remaining != null && remaining.isAlive()) {
                if (!stopping) terminate(remaining, pid)
                try {
                    remaining.waitFor()
                } catch (e: InterruptedException) {
                    forceKill(remaining, pid)
                }
            }
            val finished = Thread.currentThread()
            val failure = error
            main.post(Runnable { finish(finished, failure) })
        }
    }

    private fun finish(worker: Thread?, failure: String?) {
        if (supervisor !== worker) return
        if (!stopping && failure != null) fail(failure)
        val startAgain = startAfterStop
        shutdown(startAgain)
        if (startAgain) begin()
    }

    private fun requestStop() {
        VpnCore.setVpnDesired(this, false)
        synchronized(lock) {
            pendingCoreTunWanted = null
            main.removeCallbacks(deferredCoreTun)
            startAfterStop = false
            if (stopping) return
            if (supervisor != null) {
                stopping = true
                VpnCore.clearReady(this)
                if (kernel != null) Companion.terminate(kernel!!, kernelPid)
                else supervisor!!.interrupt()
                return
            }
        }
        shutdown(false)
    }

    private fun restartPending(): Boolean {
        synchronized(lock) { return restartRequested }
    }

    /** Clears a requested restart, after the kernel it stopped has exited.  */
    @Throws(InterruptedException::class)
    private fun takeRestart(): Boolean {
        val old: Process?
        synchronized(lock) {
            if (!restartRequested) return false
            restartRequested = false
            old = kernel
        }
        // terminate() force-kills it within 3 seconds; the next one needs its ports.
        if (old != null) old.waitFor()
        synchronized(lock) {
            if (kernel === old) {
                kernel = null
                kernelPid = 0
            }
        }
        return true
    }

    private fun activeWorker(): Boolean {
        synchronized(lock) { return !stopping && supervisor === Thread.currentThread() }
    }

    @Throws(IOException::class)
    private fun prepare() {
        if (!VpnCore.kernel(this).isFile() || !VpnCore.launcher(this)
                .isFile()
        ) throw IOException(getString(R.string.vpn_no_kernel))
        if (!dev.calibox.android.app.ProfileStore.ensureSharedProfile(this).isFile()) throw IOException(getString(R.string.vpn_no_profile))
        if (!VpnCore.hasVpnSupport(this)) throw IOException(getString(R.string.vpn_core_compat_required))
        VpnCore.installGeoData(this)
        synchronized(lock) {
            if (!activeWorker()) return
            val createdProtector = SocketProtector(
                this,
                { synchronized(lock) { tun != null } },
                { wanted -> handleCoreTunRequest(wanted) }
            )
            val createdOwnerResolver = try {
                OwnerResolver(this) { synchronized(lock) { tun != null } }
            } catch (e: IOException) {
                try {
                    createdProtector.close()
                } catch (_: IOException) {
                }
                throw e
            }
            protector = createdProtector
            ownerResolver = createdOwnerResolver
        }
        applyTun()
        registerPhysicalNetworkWatcher()
    }

    private fun registerPhysicalNetworkWatcher() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val thread = HandlerThread("calibox-vpn-netwatch").apply { start() }
        val handler = Handler(thread.looper)
        val useBestMatching = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val tracker = UnderlyingNetworkTracker(useSystemBestMatching = useBestMatching)
        val physicalReq = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val allCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val info = buildPhysicalNetInfo(network, caps) ?: return
                val update = synchronized(lock) {
                    if (stopping || networkTracker !== tracker) return
                    knownPhysicalNetworks[network.networkHandle] = network
                    tracker.onPhysicalAvailable(info)
                }
                applyNetworkUpdate(update, handler)
            }

            override fun onLost(network: Network) {
                val update = synchronized(lock) {
                    if (stopping || networkTracker !== tracker) return
                    knownPhysicalNetworks.remove(network.networkHandle)
                    tracker.onPhysicalLost(network.networkHandle)
                }
                applyNetworkUpdate(update, handler)
            }
        }

        val defaultCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val info = buildPhysicalNetInfo(network, caps)
                val update = synchronized(lock) {
                    if (stopping || networkTracker !== tracker) return
                    if (info == null) {
                        tracker.onDefaultHidden()
                    } else {
                        knownPhysicalNetworks[network.networkHandle] = network
                        tracker.onDefaultChanged(info)
                    }
                }
                applyNetworkUpdate(update, handler)
            }

            override fun onLost(network: Network) {
                val update = synchronized(lock) {
                    if (stopping || networkTracker !== tracker) return
                    tracker.onDefaultLost(network.networkHandle)
                }
                applyNetworkUpdate(update, handler)
            }
        }

        var registeredAll = false
        var registeredDefault = false
        try {
            val initialUpdate = synchronized(lock) {
                if (!activeWorker()) {
                    thread.quitSafely()
                    return
                }
                netNotifyThread = thread
                netNotifyHandler = handler
                allPhysicalCallback = allCallback
                defaultPhysicalCallback = defaultCallback
                networkTracker = tracker
                knownPhysicalNetworks.clear()
                tracker.initialize()
            }
            applyNetworkUpdate(initialUpdate, handler)

            cm.registerNetworkCallback(physicalReq, allCallback, handler)
            registeredAll = true
            if (useBestMatching) {
                cm.registerBestMatchingNetworkCallback(physicalReq, defaultCallback, handler)
            } else {
                cm.registerDefaultNetworkCallback(defaultCallback, handler)
            }
            registeredDefault = true

            // The service may have stopped before there was anything to unregister.
            if (synchronized(lock) { allPhysicalCallback !== allCallback }) {
                try { cm.unregisterNetworkCallback(allCallback) } catch (_: Exception) {}
                try { cm.unregisterNetworkCallback(defaultCallback) } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "physical network watcher unavailable", e)
            if (registeredAll) {
                try { cm.unregisterNetworkCallback(allCallback) } catch (_: Exception) {}
            }
            if (registeredDefault) {
                try { cm.unregisterNetworkCallback(defaultCallback) } catch (_: Exception) {}
            }
            synchronized(lock) {
                if (allPhysicalCallback === allCallback) {
                    allPhysicalCallback = null
                    defaultPhysicalCallback = null
                    networkTracker = null
                    knownPhysicalNetworks.clear()
                    netNotifyThread = null
                    netNotifyHandler = null
                }
            }
            thread.quitSafely()
        }
    }

    private fun buildPhysicalNetInfo(network: Network, caps: NetworkCapabilities): UnderlyingNetworkTracker.NetInfo? {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val eth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val rank = when {
            eth -> UnderlyingNetworkTracker.TRANSPORT_ETHERNET
            wifi -> UnderlyingNetworkTracker.TRANSPORT_WIFI
            cell -> UnderlyingNetworkTracker.TRANSPORT_CELLULAR
            else -> UnderlyingNetworkTracker.TRANSPORT_OTHER
        }
        return UnderlyingNetworkTracker.NetInfo(
            handle = network.networkHandle,
            validated = validated,
            transportRank = rank
        )
    }

    private fun applyNetworkUpdate(update: UnderlyingNetworkTracker.Update, handler: Handler) {
        if (update.cancelOfflineDebounce) {
            handler.removeCallbacks(applyOfflineUnderlying)
        }
        if (update.scheduleOfflineDebounce) {
            handler.removeCallbacks(applyOfflineUnderlying)
            val delay = synchronized(lock) { networkTracker?.offlineDebounceMs }
                ?: UnderlyingNetworkTracker.DEFAULT_OFFLINE_DEBOUNCE_MS
            handler.postDelayed(applyOfflineUnderlying, delay)
        }
        if (update.underlyingChanged) {
            applyUnderlyingTarget(update.underlyingTarget)
        }
        if (update.notifyCoreNetworkChanged) {
            handler.post(dispatchNetChanged)
        }
    }

    private fun onOfflineDebounceFired() {
        val update = synchronized(lock) {
            if (stopping || supervisor == null) return
            networkTracker?.onOfflineDebounceFired() ?: return
        }
        if (update.underlyingChanged) {
            applyUnderlyingTarget(update.underlyingTarget)
        }
    }

    private fun applyUnderlyingTarget(target: UnderlyingNetworkTracker.UnderlyingTarget) {
        val networks: Array<Network>? = synchronized(lock) {
            if (stopping || tun == null || networkTracker?.currentTarget() != target) return
            when (target) {
                is UnderlyingNetworkTracker.UnderlyingTarget.Offline -> emptyArray()
                is UnderlyingNetworkTracker.UnderlyingTarget.FollowSystemDefault -> null
                is UnderlyingNetworkTracker.UnderlyingTarget.Explicit -> {
                    val net = knownPhysicalNetworks[target.handle]
                    if (net != null) arrayOf(net) else null
                }
            }
        }
        try {
            setUnderlyingNetworks(networks)
        } catch (e: Exception) {
            Log.w(TAG, "setUnderlyingNetworks failed", e)
        }
    }

    private fun notifyCoreNetworkChanged() {
        val controller: VpnCore.ControllerInfo
        synchronized(lock) {
            if (stopping || kernel == null || !VpnCore.ready(this)) return
            controller = activeController ?: return
        }
        try {
            CoreApi.request(controller.port, controller.secret, "/network/changed", "POST", "{}")
        } catch (_: Exception) {
        }
        dev.calibox.android.app.NetworkRuntime.onDaemonTick(
            context = this,
            port = controller.port,
            secret = controller.secret,
            deviceIdle = false,
            forceImmediate = true
        )
    }

    /** Opens the VPN when it is wanted and closes it when not.  */
    @Throws(IOException::class)
    private fun applyTun() {
        if (synchronized(lock) { tunWanted }) {
            establishTun()
        } else {
            val previous: ParcelFileDescriptor?
            synchronized(lock) {
                previous = tun
                tun = null
            }
            closeQuietly(previous)
        }
        VpnCore.markTun(this, synchronized(lock) { tun != null })
    }

    /** Builds the VPN, replacing (and closing) any earlier TUN of this service.  */
    @Throws(IOException::class)
    private fun establishTun(alive: () -> Boolean = { activeWorker() }) {
        val builder: Builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(VpnCore.MTU)
            .addAddress(VpnCore.TUN_ADDRESS4, 30)
            .addDnsServer(VpnCore.TUN_DNS)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    this, 4,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        applyRoutes(builder)
        applyAppFilter(builder)
        // A revoke or stop meanwhile: do not take the VPN back from whoever has it now.
        val previous: ParcelFileDescriptor?
        val target: UnderlyingNetworkTracker.UnderlyingTarget?
        synchronized(lock) {
            if (!alive()) return
            val established = builder.establish()
            if (established == null) {
                VpnCore.setVpnDesired(this, false)
                throw IOException(getString(R.string.vpn_permission_denied))
            }
            previous = tun
            tun = established
            target = networkTracker?.currentTarget()
        }
        if (target != null) applyUnderlyingTarget(target)
        closeQuietly(previous)
    }

    /** Everything, or everything but the local network; the TUN's own subnet (with the DNS) always.  */
    private fun applyRoutes(builder: Builder) {
        val bypass = VpnCore.vpnBypassPrivate(this)
        val ipv6 = VpnCore.vpnIpv6(this)
        for (route in Routes.complement(if (bypass) Routes.LOCAL4 else emptyList(), false))
            builder.addRoute(route.address, route.length)
        if (bypass) Routes.network(VpnCore.TUN_ADDRESS4, 30).let { builder.addRoute(it.address, it.length) }
        if (!ipv6) return
        builder.addAddress(VpnCore.TUN_ADDRESS6, 126)
        for (route in Routes.complement(if (bypass) Routes.LOCAL6 else emptyList(), true))
            builder.addRoute(route.address, route.length)
        if (bypass) Routes.network(VpnCore.TUN_ADDRESS6, 126).let { builder.addRoute(it.address, it.length) }
    }

    /**
     * Per-app routing through VpnService, since without root the kernel cannot map packages
     * to uids. This app always stays inside: system/mixed TCP replies must come back to the TUN.
     * Uninstalled packages are skipped; Android rejects them.
     */
    private fun applyAppFilter(builder: Builder) {
        val options = VpnCore.options(this)
        val mode = VpnCore.appMode(options)
        if (mode == VpnCore.APPS_ALL) return
        val self = getPackageName()
        val allow = mode == VpnCore.APPS_ALLOW
        var added = false
        for (name in VpnCore.apps(options)) {
            if (name == self) continue
            try {
                if (allow) builder.addAllowedApplication(checkNotNull(name))
                else builder.addDisallowedApplication(checkNotNull(name))
                added = true
            } catch (e: NameNotFoundException) {
                Log.i(TAG, "per-app routing skips missing package " + name)
            }
        }
        if (allow) {
            try {
                builder.addAllowedApplication(self!!)
            } catch (e: NameNotFoundException) {
                throw IllegalStateException("VPN package disappeared", e)
            }
            if (!added) {
                Log.w(TAG, "per-app allow list has no installed apps; keeping only self in VPN")
                VpnCore.setLastError(this, getString(R.string.apps_allow_empty_warning))
            }
        }
    }

    /** Acquires an exclusive lock on vpn.lock while the VPN supervisor is running. */
    @Throws(IOException::class, InterruptedException::class)
    private fun bindAliveLock() {
        val file = VpnCore.vpnLockFile(this)
        file.parentFile?.mkdirs()
        for (attempt in 0..19) {
            val raf = java.io.RandomAccessFile(file, "rw")
            val channel = raf.channel
            try {
                val held = channel.tryLock()
                if (held != null) {
                    synchronized(lock) {
                        if (activeWorker()) {
                            aliveRaf = raf
                            aliveChannel = channel
                            aliveLock = held
                            localLockHeld = true
                            return
                        }
                    }
                    held.release()
                }
            } catch (_: java.nio.channels.OverlappingFileLockException) {
            }
            try { channel.close() } catch (_: IOException) {}
            try { raf.close() } catch (_: IOException) {}
            if (!activeWorker()) return
            Thread.sleep(50)
        }
        throw IOException("VPN service status lock busy")
    }

    /** Starts the launcher, which execs the kernel once it has the TUN on fd 3.  */
    @Throws(IOException::class, InterruptedException::class)
    private fun launch(controller: VpnCore.ControllerInfo, withTun: Boolean): Process {
        if (!activeWorker()) throw InterruptedException()
        VpnCore.writePanel(this, controller)
        // StatusService is already a foreground service; update it after every core restart.
        main.post(Runnable {
            if (!stopping && StatusService.isServiceRunning) startStatusService()
        })
        val socket = "dev.calibox.tsu.vpn-exec." + UUID.randomUUID()
        val command: MutableList<String?> = ArrayList<String?>()
        command.add(VpnCore.launcher(this).getAbsolutePath())
        command.add(socket)
        command.add(VpnCore.kernel(this).getAbsolutePath())
        command.add("-d")
        command.add(VpnCore.workDir(this).getAbsolutePath())
        command.add("-c")
        command.add(VpnCore.launchConfig(this).getAbsolutePath())
        if (controller.address == null) {
            command.add("-ext-ctl")
            command.add(VpnCore.DEFAULT_CONTROLLER)
        }
        // Appended, not replaced, so the log history survives restarts.
        VpnCore.rotateLog(this)
        val log = VpnCore.log(this)
        val builder = ProcessBuilder(command).directory(VpnCore.workDir(this))
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        synchronized(lock) {
            if (!activeWorker() || protector == null || ownerResolver == null) throw InterruptedException()
            if (restartRequested) throw IOException("restart pending")
            builder.environment().put("CALIBOX_PROTECT_SOCKET", protector!!.name)
            builder.environment().put("CALIBOX_OWNER_SOCKET", ownerResolver!!.name)
            if (withTun) {
                builder.environment().put("CALIBOX_TUN_FD", VpnCore.TUN_FD.toString())
            }
        }
        val process = builder.start()
        synchronized(lock) {
            if (!activeWorker()) {
                process.destroyForcibly()
                process.waitFor()
                throw InterruptedException()
            }
            kernel = process
            activeController = controller
            // Requested while the runtime was being prepared: abort before handing over the TUN fd
            // so calibox-vpn-exec exits immediately on SIGTERM without exec'ing calibox-core.
            if (restartRequested) {
                terminate(process, 0)
                throw IOException("restart pending")
            }
        }
        handOverTun(process, socket, withTun)
        return process
    }

    @Throws(IOException::class, InterruptedException::class)
    private fun handOverTun(process: Process, name: String, withTun: Boolean) {
        val descriptor: ParcelFileDescriptor
        synchronized(lock) {
            // The launcher always passes fd 3 on; without the VPN the core leaves it unused.
            descriptor = if (!withTun) {
                ParcelFileDescriptor.open(java.io.File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                if (tun == null) throw IOException(getString(R.string.vpn_permission_denied))
                ParcelFileDescriptor.dup(tun!!.getFileDescriptor())
            }
        }
        descriptor.use { copy ->
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (true) {
                try {
                    LocalSocket().use { socket ->
                        socket.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
                        val peer = socket.getPeerCredentials()
                        if (peer.getUid() != android.os.Process.myUid() || peer.getPid() <= 0) throw IOException("Invalid VPN launcher peer")
                        synchronized(lock) {
                            if (!activeWorker()) throw InterruptedException()
                            // The launcher execs the kernel without changing PID.
                            kernelPid = peer.getPid()
                            if (restartRequested) {
                                terminate(process, kernelPid)
                                throw IOException("restart pending")
                            }
                        }
                        socket.setFileDescriptorsForSend(arrayOf<FileDescriptor?>(copy.getFileDescriptor()))
                        socket.getOutputStream().write(1)
                        return
                    }
                } catch (e: IOException) {
                    // The launcher has not bound its socket yet.
                    if (!process.isAlive() || SystemClock.elapsedRealtime() > deadline || !activeWorker()) throw IOException(
                        getString(
                            R.string.vpn_kernel_exited,
                            VpnCore.tail(readLog(), 4)
                        ), e
                    )
                    Thread.sleep(10)
                }
            }
        }
    }

    /** The controller may open before the core starts its TUN listener.  */
    @Throws(IOException::class, InterruptedException::class)
    private fun waitForApi(
        process: java.lang.Process,
        controller: VpnCore.ControllerInfo,
        withTun: Boolean,
        initialLogOffset: Long = 0L
    ): Boolean {
        val logFile = VpnCore.log(this)
        var logOffset = initialLogOffset
        var activeDownload: GeoDownload? = null
        var sawRuntimeDownload = false
        try {
            return CoreReadiness.await(
                process,
                BooleanSupplier {
                    val response = CoreApi.request(
                        controller.port,
                        controller.secret, "/configs", "GET", ""
                    )
                    if (response.code != 200 || response.json == null) return@BooleanSupplier false
                    if (!withTun) return@BooleanSupplier true
                    val activeTun = response.json.optJSONObject("tun")
                    activeTun != null && activeTun.optBoolean("enable")
                },
                BooleanSupplier { activeWorker() && !restartPending() },
                CORE_READY_TIMEOUT_MS,
                BooleanSupplier {
                    val scan = GeoDownloadState.scanLogTail(logFile, logOffset)
                    logOffset = scan.nextOffset
                    if (scan.hasUpdate) {
                        val next = GeoDownload.fromRecord(scan.latest)
                        if (next != null) sawRuntimeDownload = true
                        activeDownload = next
                        showDownload(next)
                        GeoDownload.report(this, next)
                    }
                    scan.sawActivity || activeDownload != null
                }
            )
        } catch (e: TimeoutException) {
            val details = VpnCore.tail(readLog(), 4)
            val message: String? = getString(R.string.vpn_api_timeout)
            throw IOException(if (details.isEmpty()) message else message + "\n" + details, e)
        } finally {
            if (sawRuntimeDownload) GeoDownload.report(this, null)
        }
    }

    private fun readLog(): String {
        try {
            return VpnCore.read(VpnCore.log(this), 4 * 1024 * 1024)
        } catch (e: IOException) {
            return ""
        }
    }

    private fun fail(message: String) {
        VpnCore.setVpnDesired(this, false)
        VpnCore.setLastError(this, message)
        StatusService.createChannel(this)
        val open = PendingIntent.getActivity(
            this, 3,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        getSystemService<NotificationManager?>(NotificationManager::class.java)!!.notify(
            StatusService.NOTIFICATION_ID + 1,
            Notification.Builder(this, StatusService.CHANNEL)
                .setSmallIcon(R.drawable.ic_calibox_status)
                .setContentTitle(getString(R.string.vpn_failed))
                .setContentText(message)
                .setStyle(BigTextStyle().bigText(message))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    /** Finishes on the main thread, after the child exits or Android destroys the service.  */
    private fun shutdown(keepService: Boolean) {
        val process: java.lang.Process?
        val pid: Int
        val descriptor: ParcelFileDescriptor?
        val heldLock: java.nio.channels.FileLock?
        val heldChannel: java.nio.channels.FileChannel?
        val heldRaf: java.io.RandomAccessFile?
        val worker: Thread?
        val protection: SocketProtector?
        val ownerLookup: OwnerResolver?
        val allNetCb: ConnectivityManager.NetworkCallback?
        val defaultNetCb: ConnectivityManager.NetworkCallback?
        val netThread: HandlerThread?
        val netHandler: Handler?
        val unregisterDoze: Boolean
        synchronized(lock) {
            pendingCoreTunWanted = null
            main.removeCallbacks(deferredCoreTun)
            if (stopping && supervisor == null && tun == null && kernel == null) return
            stopping = true
            unregisterDoze = dozeReceiverRegistered
            dozeReceiverRegistered = false
            VpnCore.clearReady(this)
            VpnCore.markTun(this, false)
            GeoDownload.snapshotFile(this).delete()
            process = kernel
            pid = kernelPid
            descriptor = tun
            localLockHeld = false
            heldLock = aliveLock
            heldChannel = aliveChannel
            heldRaf = aliveRaf
            worker = supervisor
            protection = protector
            ownerLookup = ownerResolver
            allNetCb = allPhysicalCallback
            defaultNetCb = defaultPhysicalCallback
            netThread = netNotifyThread
            netHandler = netNotifyHandler
            kernel = null
            kernelPid = 0
            activeController = null
            tun = null
            aliveLock = null
            aliveChannel = null
            aliveRaf = null
            supervisor = null
            protector = null
            ownerResolver = null
            allPhysicalCallback = null
            defaultPhysicalCallback = null
            networkTracker = null
            knownPhysicalNetworks.clear()
            netNotifyThread = null
            netNotifyHandler = null
            restartRequested = false
            startAfterStop = false
            if (instance == this) instance = null
        }
        netHandler?.removeCallbacks(dispatchNetChanged)
        netHandler?.removeCallbacks(applyOfflineUnderlying)
        if (unregisterDoze) {
            try {
                unregisterReceiver(dozeReceiver)
            } catch (_: IllegalArgumentException) {
            }
        }
        val cm = getSystemService(ConnectivityManager::class.java)
        if (allNetCb != null) {
            try {
                cm?.unregisterNetworkCallback(allNetCb)
            } catch (_: Exception) {
            }
        }
        if (defaultNetCb != null) {
            try {
                cm?.unregisterNetworkCallback(defaultNetCb)
            } catch (_: Exception) {
            }
        }
        netThread?.quitSafely()
        if (!keepService && worker != null) {
            stopService(Intent(this, StatusService::class.java))
            TunTileService.publishUnavailable(this)
        }
        if (protection != null) {
            try {
                protection.close()
            } catch (ignored: IOException) {
            }
        }
        if (ownerLookup != null) {
            try {
                ownerLookup.close()
            } catch (ignored: IOException) {
            }
        }
        if (process != null) {
            // SIGTERM lets the kernel save its cache; the supervisor sees it exit and returns.
            // Not waited for here, since this may be the main thread.
            terminate(process, pid)
        } else if (worker != null && worker !== Thread.currentThread()) {
            // Still setting up or between restarts: nothing to wait for.
            worker.interrupt()
        }
        closeQuietly(descriptor)
        try { heldLock?.release() } catch (_: IOException) {}
        try { heldChannel?.close() } catch (_: IOException) {}
        try { heldRaf?.close() } catch (_: IOException) {}
        ServiceWidget.refresh(this)
        if (!keepService) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    companion object {
        private const val TAG = "CaliboxVpn"
        private const val ACTION_START = VpnLifecyclePolicy.ACTION_START
        private const val ACTION_STOP = VpnLifecyclePolicy.ACTION_STOP
        private const val ACTION_RESTART = VpnLifecyclePolicy.ACTION_RESTART
        private const val EXTRA_TUN = "tun"

        /** Kernel crashes allowed within [.CRASH_WINDOW_MS] before VPN mode gives up.  */
        private const val CRASH_LIMIT = 5
        private const val CRASH_WINDOW_MS: Long = 60000

        // GEO rules load before the controller opens. Full profiles can take over 20 seconds
        // on older phones, and a missing database may need a download.
        private const val CORE_READY_TIMEOUT_MS: Long = 120000

        @Volatile
        private var instance: VpnCoreService? = null

        @Volatile
        internal var localLockHeld: Boolean = false

        /** Starts the core, with the VPN on or off; a running core just switches its VPN.  */
        fun start(context: Context, tun: Boolean = true) {
            val intent = Intent(context, VpnCoreService::class.java).setAction(ACTION_START).putExtra(EXTRA_TUN, tun)
            // A running service would not call startForeground() again for a foreground start.
            if (VpnCore.running(context)) context.startService(intent)
            else context.startForegroundService(intent)
        }

        fun startStandby(context: Context) {
            if (VpnCore.running(context)) return
            context.startForegroundService(
                Intent(context, VpnCoreService::class.java).setAction(VpnLifecyclePolicy.ACTION_STANDBY)
            )
        }

        fun stop(context: Context) {
            val service: VpnCoreService? = instance
            if (service != null) {
                service.main.post(Runnable { service.requestStop() })
                return
            }
            context.startService(Intent(context, VpnCoreService::class.java).setAction(ACTION_STOP))
        }

        fun restart(context: Context) {
            context.startService(Intent(context, VpnCoreService::class.java).setAction(ACTION_RESTART))
        }

        val isActive: Boolean
            /** In the :service process, whether VPN mode currently owns the core.  */
            get() {
                val service: VpnCoreService? = instance
                return service != null && !service.stopping
            }

        val tunActive: Boolean
            /** In the :service process, whether the running core has the VPN on.  */
            get() {
                val service: VpnCoreService? = instance
                return service != null && !service.stopping && service.tun != null
            }

        private fun closeQuietly(descriptor: ParcelFileDescriptor?) {
            if (descriptor == null) return
            try {
                descriptor.close()
            } catch (ignored: IOException) {
            }
        }

        private fun terminate(process: java.lang.Process, pid: Int) {
            if (!process.isAlive()) return
            process.destroy()
            Thread(Runnable {
                try {
                    if (process.waitFor(6, TimeUnit.SECONDS)) return@Runnable
                } catch (ignored: InterruptedException) {
                }
                forceKill(process, pid)
            }, "calibox-vpn-kill").start()
        }

        private fun forceKill(process: java.lang.Process, pid: Int) {
            if (!process.isAlive()) return
            if (pid == 0) {
                process.destroyForcibly()
                return
            }
            // Android's UNIXProcess can implement destroyForcibly() as another SIGTERM.
            try {
                Os.kill(pid, OsConstants.SIGKILL)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.ESRCH) Log.w(TAG, "Unable to kill VPN core", e)
            }
        }
    }
}
