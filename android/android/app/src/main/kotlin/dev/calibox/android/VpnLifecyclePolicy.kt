package dev.calibox.android

/**
 * Pure JVM decision logic for non-root VPN boot/upgrade auto-start, Always-On handling,
 * START_STICKY recovery, and crash circuit-breaking. No Android framework dependencies.
 */
object VpnLifecyclePolicy {
    const val ACTION_BOOT_COMPLETED: String = "android.intent.action.BOOT_COMPLETED"
    const val ACTION_MY_PACKAGE_REPLACED: String = "android.intent.action.MY_PACKAGE_REPLACED"
    const val ACTION_VPN_SERVICE_INTERFACE: String = "android.net.VpnService"
    const val ACTION_STANDBY = "dev.calibox.tsu.VPN_STANDBY"
    const val ACTION_RESTORE = "dev.calibox.tsu.VPN_RESTORE"
    const val ACTION_START: String = "dev.calibox.tsu.VPN_START"
    const val ACTION_STOP: String = "dev.calibox.tsu.VPN_STOP"
    const val ACTION_RESTART: String = "dev.calibox.tsu.VPN_RESTART"

    const val DEFAULT_CRASH_LIMIT: Int = 5
    const val DEFAULT_CRASH_WINDOW_MS: Long = 60_000L
    const val FAST_FAIL_MS: Long = 2_000L

    enum class BroadcastAction {
        START_VPN,
        CLEAR_DESIRED_AND_IGNORE,
        IGNORE
    }

    enum class ServiceAction {
        START_OR_SWITCH_TUN,
        RESTART_KERNEL,
        STOP_SERVICE
    }

    data class StartCommandDecision(
        val action: ServiceAction,
        val tunWanted: Boolean? = null,
        /** Non-null means the persisted "user wants VPN on" flag must be updated to this value. */
        val desiredStateUpdate: Boolean? = null,
        val sticky: Boolean = false
    )

    fun isSupportedAutoStartBroadcast(action: String?): Boolean {
        return action == ACTION_BOOT_COMPLETED || action == ACTION_MY_PACKAGE_REPLACED
    }

    /**
     * Decides whether a BOOT_COMPLETED or MY_PACKAGE_REPLACED broadcast should start VPN mode.
     * Starts only when: supported action, VPN mode is active, user enabled boot start, user last
     * left VPN on (did not actively stop/revoke/crash-stop), VPN permission is still granted,
     * profile & kernel exist, and TUN is not already active.
     */
    fun decideBroadcastAutoStart(
        action: String?,
        vpnMode: Boolean,
        bootStartEnabled: Boolean,
        desiredRunning: Boolean,
        vpnPermissionGranted: Boolean,
        profileReady: Boolean,
        alreadyRunningWithTun: Boolean
    ): BroadcastAction {
        if (!isSupportedAutoStartBroadcast(action)) return BroadcastAction.IGNORE
        if (!vpnMode || !bootStartEnabled || !desiredRunning) return BroadcastAction.IGNORE
        if (!vpnPermissionGranted) return BroadcastAction.CLEAR_DESIRED_AND_IGNORE
        if (!profileReady || alreadyRunningWithTun) return BroadcastAction.IGNORE
        return BroadcastAction.START_VPN
    }

    /**
     * Decides how VpnCoreService.onStartCommand should handle an incoming or sticky-redelivered
     * intent, how to update the persisted desired flag, and whether to return START_STICKY.
     */
    fun decideStartCommand(
        action: String?,
        hasIntent: Boolean,
        extraTun: Boolean,
        vpnMode: Boolean,
        desiredRunning: Boolean?,
        vpnPermissionGranted: Boolean,
        currentlyRunning: Boolean,
        currentlyTunWanted: Boolean
    ): StartCommandDecision {
        val stop = StartCommandDecision(ServiceAction.STOP_SERVICE)
        val clear = stop.copy(desiredStateUpdate = false)
        if (action == ACTION_STOP) return clear
        if (!vpnMode) return stop
        val start = StartCommandDecision(ServiceAction.START_OR_SWITCH_TUN, tunWanted = true, sticky = true)
        if (!hasIntent || action == ACTION_RESTORE) {
            if (desiredRunning != true) return stop
            return if (vpnPermissionGranted) start else clear
        }
        return when (action) {
            ACTION_STANDBY -> {
                val keepTun = currentlyRunning && currentlyTunWanted
                start.copy(tunWanted = keepTun, sticky = keepTun && desiredRunning == true)
            }
            ACTION_RESTART -> if (!currentlyRunning) stop else StartCommandDecision(
                ServiceAction.RESTART_KERNEL, currentlyTunWanted,
                sticky = currentlyTunWanted && desiredRunning == true
            )
            ACTION_VPN_SERVICE_INTERFACE, null -> when {
                desiredRunning == false -> stop
                !vpnPermissionGranted -> clear
                else -> start.copy(desiredStateUpdate = true)
            }
            ACTION_START -> when {
                !extraTun -> start.copy(tunWanted = false, desiredStateUpdate = false, sticky = false)
                !vpnPermissionGranted -> clear
                else -> start.copy(desiredStateUpdate = true)
            }
            else -> stop
        }
    }

    /**
     * Records a kernel exit timestamp and returns true when the crash circuit-breaker trips
     * (either >= [limit] crashes within [windowMs] or a fast exit before the API answered).
     */
    fun recordCrashAndTripCircuitBreaker(
        crashTimestampsMs: MutableList<Long>,
        nowMs: Long,
        startedAtMs: Long,
        answered: Boolean,
        limit: Int = DEFAULT_CRASH_LIMIT,
        windowMs: Long = DEFAULT_CRASH_WINDOW_MS
    ): Boolean {
        crashTimestampsMs.add(nowMs)
        crashTimestampsMs.removeAll { nowMs - it > windowMs }
        return crashTimestampsMs.size >= limit || (!answered && nowMs - startedAtMs < FAST_FAIL_MS)
    }
}
