package dev.calibox.android

import android.app.*
import android.app.Notification.DecoratedCustomViewStyle
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import dev.calibox.android.app.Deployer
import dev.calibox.android.app.MainActivity
import dev.calibox.android.app.ServiceWidget
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.*
import kotlin.concurrent.Volatile
import kotlin.math.max

class StatusService : Service() {
    private var notifications: NotificationManager? = null

    @Volatile
    private var running = false
    private var worker: Thread? = null
    private var aliveSocket: LocalSocket? = null
    private val stateLock = Any()
    private val toggleLock = Any()
    private var stateRevision: Long = 0
    private var dashboardUrl = "https://cdash.koi.ci"
    private var hostname = "127.0.0.1"

    @Volatile
    private var port = 9090

    @Volatile
    private var secret = ""

    // The status shown as the title, kept as its string resource so it can be compared.
    @Volatile
    private var phase = R.string.notif_connecting

    @Volatile
    private var body: String? = ""

    @Volatile
    private var tun: Boolean? = null

    @Volatile
    private var interval: Long = 2000

    @Volatile
    private var downloadRate: String? = "—"

    @Volatile
    private var uploadRate: String? = "—"

    @Volatile
    private var connectionCount = -1

    @Volatile
    private var downloadTotal: String? = "—"

    @Volatile
    private var uploadTotal: String? = "—"

    @Volatile
    private var tunEnabledSinceElapsed: Long = -1
    private var lastNotificationKey: String? = null
    private var lastTileSnapshot: TileStatePolicy.Snapshot? = null
    private var panelLastModified: Long = -1L
    private var panelLength: Long = -1L

    @Volatile
    private var screenInteractive = true

    @Volatile
    private var deviceIdle = false

    @Volatile
    private var forcePanelReload = false

    @Volatile
    private var forceConfigSync = true

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val monitorLock = java.lang.Object()

    private var connsStatsEnabled = true
    private var lastConfigFetchMs: Long = -1L
    private var lastConnectionsFetchMs: Long = -1L
    private var idleTicks: Int = 0
    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> screenInteractive = false
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    forceConfigSync = true
                    if (running) wakeMonitor()
                }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    val nowIdle = context?.getSystemService(PowerManager::class.java)?.isDeviceIdleMode ?: false
                    val wasIdle = deviceIdle
                    deviceIdle = nowIdle
                    if (wasIdle && !nowIdle && running) {
                        forceConfigSync = true
                        wakeMonitor()
                    }
                }
            }
        }
    }

    private fun wakeMonitor() {
        synchronized(monitorLock) {
            monitorLock.notifyAll()
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Lang.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        body = getString(R.string.notif_waiting)
        if (!loadPanelConfig()) {
            phase = R.string.notif_invalid
            body = getString(R.string.notif_config_unreadable)
        }
        try {
            aliveSocket = LocalSocket(LocalSocket.SOCKET_DGRAM)
            aliveSocket!!.bind(
                LocalSocketAddress(
                    ALIVE_SOCKET, LocalSocketAddress.Namespace.ABSTRACT
                )
            )
        } catch (e: IOException) {
            throw IllegalStateException("Unable to bind service alive socket", e)
        }
        instance = this
        notifications = getSystemService<NotificationManager>(NotificationManager::class.java)
        createChannel(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                checkNotNull(notification()),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        lastNotificationKey = notificationKey()
        running = true
        val power = getSystemService(PowerManager::class.java)
        screenInteractive = power?.isInteractive ?: true
        deviceIdle = power?.isDeviceIdleMode ?: false
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, screenFilter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, screenFilter)
        screenReceiverRegistered = true
        if (!VpnCore.vpnMode(this)) ServiceWidget.refresh(this)
        publishTileIfChanged()
        worker = Thread(Runnable { this.monitor() }, "calibox-api-monitor")
        worker!!.start()
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config!!)
        createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        forcePanelReload = true
        forceConfigSync = true
        if (running) wakeMonitor()
        return START_NOT_STICKY
    }

    private fun reloadPanelIfChangedLocked(force: Boolean): Boolean {
        val config = File(getFilesDir(), "panel.json")
        val modified = if (config.isFile()) config.lastModified() else -1L
        val length = if (config.isFile()) config.length() else -1L
        if (!force && modified == panelLastModified && length == panelLength) return false
        val beforePort = port
        val beforeSecret = secret
        val valid = loadPanelConfig()
        if (valid && (beforePort != port || beforeSecret != secret || phase == R.string.notif_invalid)) {
            stateRevision++
            tun = null
            tunEnabledSinceElapsed = -1
            phase = R.string.notif_connecting
            body = getString(R.string.notif_waiting)
            updateNotification()
            return true
        }
        if (!valid && phase != R.string.notif_invalid) {
            stateRevision++
            tun = null
            tunEnabledSinceElapsed = -1
            phase = R.string.notif_invalid
            body = getString(R.string.notif_config_unreadable)
            updateNotification()
            return true
        }
        return false
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        instance = null
        running = false
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
            }
            screenReceiverRegistered = false
        }
        lastTileSnapshot = null
        TunTileService.publishUnavailable(this)
        wakeMonitor()
        if (worker != null) worker!!.interrupt()
        if (aliveSocket != null) {
            try {
                aliveSocket!!.close()
            } catch (ignored: IOException) {
            }
            aliveSocket = null
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications!!.cancel(NOTIFICATION_ID)
        if (!VpnCore.vpnMode(this)) ServiceWidget.refresh(this)
        super.onDestroy()
    }

    // The native app replaced the web dashboard; it stays reachable from the app's settings.
    private fun panelIntent(): PendingIntent? {
        val view = Intent(this, MainActivity::class.java)
        view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(
            this, 1, view,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notification(): Notification? {
        val toggle = Intent(this, TunReceiver::class.java)
        toggle.setAction("dev.calibox.tsu.TUN_TOGGLE")
        val toggleIntent = PendingIntent.getBroadcast(
            this, 2, toggle,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleLabel: String? = getString(
            if (tun == null)
                R.string.notif_toggle
            else
                if (tun == true) R.string.notif_turn_off else R.string.notif_turn_on
        )
        val compact = notificationView(R.layout.notification_compact, false)
        val expanded = notificationView(R.layout.notification_expanded, true)
        val builder = Notification.Builder(this, CHANNEL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder
            .setSmallIcon(R.drawable.ic_calibox_status)
            .setContentTitle(title())
            .setContentText(body)
            .setCustomContentView(compact)
            .setCustomBigContentView(expanded)
            .setStyle(DecoratedCustomViewStyle())
            .setContentIntent(panelIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setColor(statusColor())
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_manage, toggleLabel, toggleIntent
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_view, getString(R.string.notif_open),
                    panelIntent()
                ).build()
            )
            .build()
    }

    private fun updateNotification() {
        val notificationKey = notificationKey()
        if (notificationKey != lastNotificationKey) {
            lastNotificationKey = notificationKey
            notifications!!.notify(NOTIFICATION_ID, notification())
        }
        publishTileIfChanged()
    }

    private fun publishTileIfChanged() {
        val snapshot = TileStatePolicy.Snapshot(
            serviceRunning = running,
            vpnMode = VpnCore.vpnMode(this),
            tunEnabled = tun,
            phaseId = phase,
            pending = pending()
        )
        if (TileStatePolicy.shouldRefresh(lastTileSnapshot, snapshot)) {
            lastTileSnapshot = snapshot
            TunTileService.publish(this, tun, statusText(), pending())
        }
    }

    // Everything the notification renders. With TUN disabled only the state matters, so
    // traffic counters alone do not repost it; the uptime chronometer ticks on its own.
    private fun notificationKey(): String {
        val key = StringBuilder()
            .append(tun).append('\n').append(title()).append('\n')
            .append(tunEnabledSinceElapsed)
        if (false != tun || phase == R.string.notif_failed) key.append('\n')
            .append(body).append('\n').append(downloadRate)
            .append('\n').append(uploadRate).append('\n').append(connectionCount)
            .append('\n').append(downloadTotal).append('\n').append(uploadTotal)
        return key.toString()
    }

    private fun notificationView(layout: Int, expanded: Boolean): RemoteViews {
        val view = RemoteViews(getPackageName(), layout)
        view.setTextViewText(R.id.notification_status, statusText())
        view.setInt(R.id.status_dot, "setColorFilter", statusColor())
        view.setOnClickPendingIntent(R.id.notification_root, panelIntent())

        val showUptime =
            true == tun && tunEnabledSinceElapsed >= 0 && phase == R.string.notif_enabled
        view.setViewVisibility(R.id.tun_uptime, if (showUptime) View.VISIBLE else View.GONE)
        if (showUptime) view.setChronometer(
            R.id.tun_uptime, tunEnabledSinceElapsed,
            getString(R.string.notif_uptime), true
        )

        val showError = tun == null || phase == R.string.notif_failed
        val summary = if (showError)
            body
        else
            ("↓ " + downloadRate + "/s   ↑ " + uploadRate + "/s   · "
                    + connections(R.plurals.notif_connections))
        if (expanded) {
            view.setTextViewText(R.id.download_rate, "↓  " + downloadRate + "/s")
            view.setTextViewText(R.id.upload_rate, "↑  " + uploadRate + "/s")
            view.setTextViewText(
                R.id.connection_count,
                connections(R.plurals.notif_active_connections)
            )
            view.setTextViewText(
                R.id.traffic_total,
                getString(R.string.notif_session_total, downloadTotal, uploadTotal)
            )
            view.setTextViewText(R.id.notification_error, body)
            view.setViewVisibility(
                R.id.notification_metrics,
                if (showError) View.GONE else View.VISIBLE
            )
            view.setViewVisibility(
                R.id.notification_error,
                if (showError) View.VISIBLE else View.GONE
            )
        } else {
            view.setTextViewText(R.id.notification_summary, summary)
        }
        return view
    }

    private fun connections(plural: Int): String? {
        val count = connectionCount
        return if (count < 0) "—" else getResources().getQuantityString(plural, count, count)
    }

    private fun title(): String {
        return getString(R.string.app_name) + " · " + statusText()
    }

    private fun statusText(): String? {
        return getString(phase)
    }

    private fun pending(): Boolean {
        val current = phase
        return current == R.string.notif_connecting || current == R.string.notif_enabling || current == R.string.notif_disabling
    }

    private fun statusColor(): Int {
        if (pending()) return getColor(R.color.status_pending)
        if (phase == R.string.notif_failed || tun == null) return getColor(R.color.status_error)
        return getColor(if (tun == true) R.color.status_enabled else R.color.status_disabled)
    }

    private fun notificationsVisible(): Boolean {
        val nm = notifications ?: return true
        if (!nm.areNotificationsEnabled()) return false
        val ch = nm.getNotificationChannel(CHANNEL)
        return ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun refresh() {
        val revision: Long
        val reqPort: Int
        val reqSecret: String
        val knownTun: Boolean?
        val cachedConnsEnabled: Boolean
        val shouldForceConfigs: Boolean
        synchronized(stateLock) {
            shouldForceConfigs = forceConfigSync
            forceConfigSync = false
            reloadPanelIfChangedLocked(force = false)
            if (phase == R.string.notif_invalid) return
            revision = stateRevision
            reqPort = port
            reqSecret = secret
            knownTun = tun
            cachedConnsEnabled = connsStatsEnabled
        }

        val now = SystemClock.elapsedRealtime()
        val notifVisible = notificationsVisible()
        if (!deviceIdle && knownTun != null) {
            dev.calibox.android.app.NetworkRuntime.onDaemonTick(
                context = this,
                port = reqPort,
                secret = reqSecret,
                deviceIdle = deviceIdle
            )
        }
        val plan = StatusMonitorPolicy.planPoll(
            screenInteractive = screenInteractive,
            deviceIdle = deviceIdle,
            notificationsVisible = notifVisible,
            knownTun = knownTun,
            connsStatsEnabled = cachedConnsEnabled,
            forceConfigSync = shouldForceConfigs,
            nowElapsedMs = now,
            lastConfigFetchMs = lastConfigFetchMs,
            lastConnectionsFetchMs = lastConnectionsFetchMs,
            idleTicks = idleTicks,
        )
        if (!plan.shouldPoll) return

        var observedTun: Boolean? = knownTun
        var observedConnsEnabled = cachedConnsEnabled
        if (plan.fetchConfigs) {
            val config = CoreApi.request(reqPort, reqSecret, "/configs", "GET", "")
            if (config.code != 200 || config.json == null) {
                synchronized(stateLock) {
                    if (!running || revision != stateRevision) return
                    if (reloadPanelIfChangedLocked(force = true)) return
                    lastConfigFetchMs = -1L
                    lastConnectionsFetchMs = -1L
                    idleTicks = 0
                    phase = R.string.notif_unknown
                    body = getString(R.string.notif_unreachable)
                    tun = null
                    downloadRate = "—"
                    uploadRate = "—"
                    connectionCount = -1
                    downloadTotal = "—"
                    uploadTotal = "—"
                    updateNotification()
                }
                return
            }
            observedTun = tunState(config.json)
            observedConnsEnabled = config.json.optJSONObject("stats")?.optBoolean("connections", true) ?: true
            lastConfigFetchMs = now
        }

        val wantTraffic = notifVisible && observedTun == true && plan.fetchTraffic
        if (!wantTraffic) {
            synchronized(stateLock) {
                if (!running || revision != stateRevision) return
                connsStatsEnabled = observedConnsEnabled
                if (true == observedTun && tunEnabledSinceElapsed < 0) tunEnabledSinceElapsed =
                    SystemClock.elapsedRealtime()
                else if (false == observedTun) tunEnabledSinceElapsed = -1
                tun = observedTun
                phase = when (observedTun) {
                    null -> R.string.notif_unknown
                    true -> R.string.notif_enabled
                    false -> R.string.notif_disabled
                }
                idleTicks = 0
                updateNotification()
            }
            return
        }

        val traffic = CoreApi.request(reqPort, reqSecret, "/traffic", "GET", "")
        val needConnections = observedConnsEnabled && (plan.fetchConnections || lastConnectionsFetchMs < 0L)
        val activeConnections: Int? = if (traffic.code == 200 && traffic.json != null && observedConnsEnabled) {
            if (needConnections) {
                val counted = CoreApi.countConnections(reqPort, reqSecret)
                lastConnectionsFetchMs = now
                counted
            } else {
                connectionCount.takeIf { it >= 0 }
            }
        } else {
            null
        }
        synchronized(stateLock) {
            if (!running || revision != stateRevision) return
            connsStatsEnabled = observedConnsEnabled
            if (traffic.code != 200 || traffic.json == null) {
                if (reloadPanelIfChangedLocked(force = true)) return
                lastConfigFetchMs = -1L
                lastConnectionsFetchMs = -1L
                idleTicks = 0
                phase = R.string.notif_unknown
                body = getString(R.string.notif_unreachable)
                tun = null
                downloadRate = "—"
                uploadRate = "—"
                connectionCount = -1
                downloadTotal = "—"
                uploadTotal = "—"
                updateNotification()
                return
            }
            if (true == observedTun && tunEnabledSinceElapsed < 0) tunEnabledSinceElapsed =
                SystemClock.elapsedRealtime()
            else if (false == observedTun) tunEnabledSinceElapsed = -1
            tun = observedTun
            phase = when (observedTun) {
                null -> R.string.notif_unknown
                true -> R.string.notif_enabled
                false -> R.string.notif_disabled
            }
            val downBytes = traffic.json.optLong("down")
            val upBytes = traffic.json.optLong("up")
            downloadRate = human(downBytes)
            uploadRate = human(upBytes)
            connectionCount = activeConnections ?: 0
            downloadTotal = human(traffic.json.optLong("downTotal"))
            uploadTotal = human(traffic.json.optLong("upTotal"))
            idleTicks = StatusMonitorPolicy.nextIdleTicks(idleTicks, downBytes, upBytes, connectionCount)
            val details = StringBuilder()
            details.append("↓ ").append(downloadRate)
                .append("/s ↑ ").append(uploadRate).append("/s")
            if (activeConnections != null) details.append(" · ").append(connections(R.plurals.notif_connections))
            details.append(" · ").append(
                getString(
                    R.string.notif_session, downloadTotal,
                    uploadTotal
                )
            )
            details.append(" · ").append(getString(R.string.notif_tap_open))
            body = details.toString()
            updateNotification()
        }
    }

    private fun toggleTun(): Boolean {
        synchronized(toggleLock) {
            if (!running) return false
            // In VPN mode the TUN is the VPN itself: switching it restarts the core with or without it.
            if (VpnCoreService.isActive) {
                val on = !VpnCoreService.tunActive
                // Switching the VPN on needs its permission, which only the app can ask for.
                if (on && android.net.VpnService.prepare(this) != null) return false
                synchronized(stateLock) {
                    stateRevision++
                    phase = if (on) R.string.notif_enabling else R.string.notif_disabling
                    updateNotification()
                }
                VpnCoreService.start(this, on)
                return true
            }

            var previous: Boolean?
            val requestPort: Int
            val requestSecret: String
            synchronized(stateLock) {
                previous = tun
                requestPort = port
                requestSecret = secret
            }
            if (previous == null) {
                val current = CoreApi.request(
                    requestPort, requestSecret, "/configs", "GET", ""
                )
                previous = if (current.code == 200) tunState(current.json) else null
            }
            if (previous == null) return false

            val wanted = !previous
            synchronized(stateLock) {
                if (!running || port != requestPort || (secret != requestSecret)) return false
                stateRevision++
                phase =
                    if (wanted) R.string.notif_enabling else R.string.notif_disabling
                updateNotification()
            }

            var succeeded = false
            val prevRootTun = VpnCore.profileOption(this, "root-tun")
            try {
                VpnCore.setProfileOption(this, "root-tun", wanted)
                if (VpnCore.profile(this).isFile()) VpnCore.writeRuntime(this, false)
                val patchRes = CoreApi.request(
                    requestPort, requestSecret, "/configs", "PATCH",
                    JSONObject().put("tun", JSONObject().put("enable", wanted)).toString()
                )
                if (patchRes.code in 200..299) {
                    succeeded = true
                } else {
                    Deployer.restart()
                    succeeded = true
                }
            } catch (ignored: Exception) {
                try {
                    VpnCore.setProfileOption(this, "root-tun", prevRootTun)
                } catch (ignored2: IOException) {
                }
            }
            synchronized(stateLock) {
                if (!running || port != requestPort || (secret != requestSecret)) return false
                stateRevision++
                tun = if (succeeded) wanted else previous
                if (succeeded) tunEnabledSinceElapsed = if (wanted) SystemClock.elapsedRealtime() else -1
                phase = if (!succeeded)
                    R.string.notif_failed
                else
                    if (wanted) R.string.notif_enabled else R.string.notif_disabled
                if (!succeeded) body = getString(R.string.notif_rejected)
                forceConfigSync = true
                idleTicks = 0
                updateNotification()
            }
            wakeMonitor()
            return succeeded
        }
    }

    private fun loadPanelConfig(): Boolean {
        val config = File(getFilesDir(), "panel.json")
        panelLastModified = if (config.isFile()) config.lastModified() else -1L
        panelLength = if (config.isFile()) config.length() else -1L
        if (!config.isFile() || config.length() > CONFIG_SIZE_LIMIT) {
            return false
        }

        try {
            FileInputStream(config).use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                var count: Int
                while ((input.read(buffer).also { count = it }) != -1) {
                    require(bytes.size() + count <= CONFIG_SIZE_LIMIT) { "panel config too large" }
                    bytes.write(buffer, 0, count)
                }
                val value = JSONObject(String(bytes.toByteArray(), StandardCharsets.UTF_8))
                val newPort = value.optInt("port", 0)
                require(!(newPort < 1 || newPort > 65535)) { "invalid port" }
                val newInterval = value.optLong("refresh_interval_ms", 2000)
                require(!(newInterval < 500 || newInterval > 60000)) { "invalid refresh interval" }
                val newDashboardUrl = value.optString("base_url", "https://cdash.koi.ci")
                val newHostname = value.optString("hostname", "127.0.0.1")
                require(!(newDashboardUrl.isEmpty() || newHostname.isEmpty())) { "invalid dashboard location" }
                port = newPort
                secret = value.optString("secret", "")
                interval = newInterval
                dashboardUrl = newDashboardUrl
                hostname = newHostname
                return true
            }
        } catch (ignored: Exception) {
            return false
        }
    }

    private fun monitor() {
        while (running) {
            if (forcePanelReload) {
                forcePanelReload = false
                synchronized(stateLock) {
                    reloadPanelIfChangedLocked(force = true)
                }
            }
            if (!StatusMonitorPolicy.shouldPark(screenInteractive, deviceIdle)) {
                refresh()
            }
            val delayMs = StatusMonitorPolicy.nextDelayMs(
                baseIntervalMs = interval,
                screenInteractive = screenInteractive,
                deviceIdle = deviceIdle,
                notificationsVisible = notificationsVisible(),
                knownTun = tun,
                idleTicks = idleTicks,
            )
            synchronized(monitorLock) {
                if (!running) break
                if (forcePanelReload || (forceConfigSync && !StatusMonitorPolicy.shouldPark(screenInteractive, deviceIdle))) {
                    continue
                }
                try {
                    if (delayMs < 0L) {
                        monitorLock.wait()
                    } else {
                        monitorLock.wait(delayMs)
                    }
                } catch (_: InterruptedException) {
                    if (!running) break
                }
            }
        }
    }

    companion object {
        // Channel importance is fixed once created, so raising it needs a new channel id.
        const val CHANNEL: String = "calibox_status"

        // Shared with VpnCoreService, so VPN mode shows a single notification.
        const val NOTIFICATION_ID: Int = 2020
        private const val CONFIG_SIZE_LIMIT = 8192
        private const val ALIVE_SOCKET = "dev.calibox.tsu.7f3c91.alive"

        @Volatile
        private var instance: StatusService? = null

        // Recreating the channel only renames it, so its name follows the app language.
        fun createChannel(context: Context) {
            // DEFAULT keeps the status out of the folded "silent" section; alerts stay muted.
            val channel = NotificationChannel(
                CHANNEL,
                context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_DEFAULT
            )
            channel.setSound(null, null)
            channel.enableVibration(false)
            channel.enableLights(false)
            channel.setShowBadge(false)
            context.getSystemService<NotificationManager?>(NotificationManager::class.java)!!
                .createNotificationChannel(channel)
        }

        fun sendToggle(): Boolean {
            val service: StatusService? = instance
            if (service == null) return false
            return service.toggleTun()
        }

        val isServiceRunning: Boolean
            get() {
                val service: StatusService? = instance
                return service != null && service.running
            }

        fun currentTunState(): Boolean? {
            val service: StatusService? = instance
            return if (service == null) null else service.tun
        }

        fun currentStatusText(): String? {
            val service: StatusService? = instance
            return if (service == null)
                Lang.text(R.string.service_not_running)
            else
                service.statusText()
        }

        val isPending: Boolean
            /** Connecting or switching TUN, so the tile should not take another tap.  */
            get() {
                val service: StatusService? = instance
                return service != null && service.pending()
            }

        private fun human(bytes: Long): String? {
            val units = arrayOf<String?>("B", "KB", "MB", "GB", "TB")
            var amount = max(0, bytes).toDouble()
            var unit = 0
            while (amount >= 1024 && unit < units.size - 1) {
                amount /= 1024.0
                unit++
            }
            return String.format(
                Locale.ROOT, if (unit == 0) "%.0f %s" else "%.1f %s",
                amount, units[unit]
            )
        }

        private fun tunState(config: JSONObject?): Boolean? {
            val value = if (config == null) null else config.optJSONObject("tun")
            return if (value != null && value.has("enable")) value.optBoolean("enable") else null
        }
    }
}
