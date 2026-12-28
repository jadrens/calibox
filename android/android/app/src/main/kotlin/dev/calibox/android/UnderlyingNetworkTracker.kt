package dev.calibox.android

/**
 * Pure JVM tracker for physical networks, VPN setUnderlyingNetworks targets, offline debounce,
 * and default-network-only core /network/changed triggers.
 *
 * Standby physical networks are tracked for online/offline liveness but never trigger
 * /network/changed while the default physical network is unchanged.
 */
class UnderlyingNetworkTracker(
    private val useSystemBestMatching: Boolean,
    val offlineDebounceMs: Long = DEFAULT_OFFLINE_DEBOUNCE_MS
) {
    data class NetInfo(
        val handle: Long,
        val validated: Boolean = true,
        val transportRank: Int = TRANSPORT_OTHER
    )

    sealed class UnderlyingTarget {
        data object FollowSystemDefault : UnderlyingTarget()
        data class Explicit(val handle: Long) : UnderlyingTarget()
        data object Offline : UnderlyingTarget()
    }

    data class Update(
        val underlyingChanged: Boolean,
        val underlyingTarget: UnderlyingTarget,
        val scheduleOfflineDebounce: Boolean = false,
        val cancelOfflineDebounce: Boolean = false,
        val notifyCoreNetworkChanged: Boolean = false
    )

    private val physicalNetworks = LinkedHashMap<Long, NetInfo>()
    private var systemDefault: NetInfo? = null
    private var lastNotifiedHandle: Long? = null
    private var currentUnderlying: UnderlyingTarget = UnderlyingTarget.FollowSystemDefault
    private var offlinePending: Boolean = false
    private var initialized: Boolean = false

    fun currentTarget(): UnderlyingTarget = currentUnderlying

    fun hasPhysicalNetworks(): Boolean = physicalNetworks.isNotEmpty() || systemDefault != null

    fun initialize(): Update {
        offlinePending = true
        return Update(true, currentUnderlying, scheduleOfflineDebounce = true)
    }

    fun onDefaultHidden(): Update {
        systemDefault = null
        return reconcile(allowNotify = !useSystemBestMatching)
    }

    fun onPhysicalAvailable(info: NetInfo): Update {
        physicalNetworks[info.handle] = info
        if (useSystemBestMatching && systemDefault?.handle == info.handle) {
            systemDefault = info
        }
        return reconcile(allowNotify = !useSystemBestMatching)
    }

    fun onPhysicalLost(handle: Long): Update {
        physicalNetworks.remove(handle)
        if (systemDefault?.handle == handle) {
            systemDefault = null
        }
        return reconcile(allowNotify = !useSystemBestMatching)
    }

    fun onDefaultChanged(info: NetInfo): Update {
        systemDefault = info
        physicalNetworks[info.handle] = info
        return reconcile(allowNotify = true)
    }

    fun onDefaultLost(handle: Long): Update {
        if (systemDefault?.handle == handle) {
            systemDefault = null
        }
        return reconcile(allowNotify = !useSystemBestMatching)
    }

    fun onOfflineDebounceFired(): Update {
        if (!offlinePending || hasPhysicalNetworks()) {
            offlinePending = false
            return Update(
                underlyingChanged = false,
                underlyingTarget = currentUnderlying
            )
        }
        offlinePending = false
        initialized = true
        lastNotifiedHandle = null
        val changed = currentUnderlying != UnderlyingTarget.Offline
        currentUnderlying = UnderlyingTarget.Offline
        return Update(
            underlyingChanged = changed,
            underlyingTarget = currentUnderlying
        )
    }

    private fun effectiveDefault(): NetInfo? {
        if (useSystemBestMatching) {
            return systemDefault
        }
        val explicit = systemDefault
        if (explicit != null && physicalNetworks.containsKey(explicit.handle)) {
            return physicalNetworks[explicit.handle] ?: explicit
        }
        return selectBestPhysical()
    }

    private fun selectBestPhysical(): NetInfo? {
        var best: NetInfo? = null
        for (candidate in physicalNetworks.values) {
            if (best == null || compareNetworks(candidate, best) > 0) {
                best = candidate
            }
        }
        return best
    }

    private fun compareNetworks(a: NetInfo, b: NetInfo): Int {
        if (a.validated != b.validated) return if (a.validated) 1 else -1
        if (a.transportRank != b.transportRank) return a.transportRank.compareTo(b.transportRank)
        return 0
    }

    private fun reconcile(allowNotify: Boolean): Update {
        val anyPhysical = hasPhysicalNetworks()
        var scheduleOffline = false
        var cancelOffline = false

        if (!anyPhysical) {
            if (currentUnderlying != UnderlyingTarget.Offline && !offlinePending) {
                offlinePending = true
                scheduleOffline = true
            }
            return Update(
                underlyingChanged = false,
                underlyingTarget = currentUnderlying,
                scheduleOfflineDebounce = scheduleOffline,
                cancelOfflineDebounce = false,
                notifyCoreNetworkChanged = false
            )
        }

        if (offlinePending) {
            offlinePending = false
            cancelOffline = true
        }

        val effective = effectiveDefault()
        val nextTarget = if (effective != null) {
            UnderlyingTarget.Explicit(effective.handle)
        } else {
            val fallback = selectBestPhysical()
            if (fallback != null) UnderlyingTarget.Explicit(fallback.handle)
            else UnderlyingTarget.FollowSystemDefault
        }
        val underlyingChanged = nextTarget != currentUnderlying
        currentUnderlying = nextTarget

        var notify = false
        if (allowNotify && effective != null) {
            if (!initialized) {
                initialized = true
                lastNotifiedHandle = effective.handle
            } else if (effective.handle != lastNotifiedHandle) {
                lastNotifiedHandle = effective.handle
                notify = true
            }
        }

        return Update(
            underlyingChanged = underlyingChanged,
            underlyingTarget = currentUnderlying,
            scheduleOfflineDebounce = false,
            cancelOfflineDebounce = cancelOffline,
            notifyCoreNetworkChanged = notify
        )
    }

    companion object {
        const val DEFAULT_OFFLINE_DEBOUNCE_MS: Long = 2500L

        const val TRANSPORT_OTHER: Int = 0
        const val TRANSPORT_CELLULAR: Int = 1
        const val TRANSPORT_WIFI: Int = 2
        const val TRANSPORT_ETHERNET: Int = 3
    }
}
