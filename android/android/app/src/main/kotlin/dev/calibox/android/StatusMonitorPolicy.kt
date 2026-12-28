package dev.calibox.android

/**
 * Pure polling and wake-up policy for StatusService.
 *
 * Keeps StatusService parked (0 wakeups, 0 HTTP requests) when the screen is off or the device
 * is in Doze, avoids fetching traffic/connection metrics when no UI is viewing them (standby or
 * notifications disabled), and backs off polling when active traffic is idle.
 */
internal object StatusMonitorPolicy {
    const val CONFIG_SYNC_INTERVAL_MS: Long = 30_000L
    const val CONNECTIONS_ACTIVE_INTERVAL_MS: Long = 10_000L
    const val CONNECTIONS_IDLE_INTERVAL_MS: Long = 30_000L
    const val STANDBY_POLL_INTERVAL_MS: Long = 30_000L
    const val HIDDEN_NOTIF_POLL_INTERVAL_MS: Long = 30_000L
    const val IDLE_BACKOFF_TICKS: Int = 3
    const val IDLE_POLL_MIN_MS: Long = 6_000L

    data class PollPlan(
        val shouldPoll: Boolean,
        val fetchConfigs: Boolean,
        val fetchTraffic: Boolean,
        val fetchConnections: Boolean,
    )

    fun shouldPark(screenInteractive: Boolean, deviceIdle: Boolean): Boolean {
        return !screenInteractive || deviceIdle
    }

    fun planPoll(
        screenInteractive: Boolean,
        deviceIdle: Boolean,
        notificationsVisible: Boolean,
        knownTun: Boolean?,
        connsStatsEnabled: Boolean,
        forceConfigSync: Boolean,
        nowElapsedMs: Long,
        lastConfigFetchMs: Long,
        lastConnectionsFetchMs: Long,
        idleTicks: Int,
    ): PollPlan {
        if (shouldPark(screenInteractive, deviceIdle)) {
            return PollPlan(
                shouldPoll = false,
                fetchConfigs = false,
                fetchTraffic = false,
                fetchConnections = false,
            )
        }
        val needConfigs = forceConfigSync ||
            knownTun == null ||
            lastConfigFetchMs < 0L ||
            (nowElapsedMs - lastConfigFetchMs) >= CONFIG_SYNC_INTERVAL_MS

        if (!notificationsVisible || knownTun == false) {
            return PollPlan(
                shouldPoll = needConfigs,
                fetchConfigs = needConfigs,
                fetchTraffic = false,
                fetchConnections = false,
            )
        }

        if (knownTun == null) {
            return PollPlan(
                shouldPoll = true,
                fetchConfigs = true,
                fetchTraffic = true,
                fetchConnections = connsStatsEnabled,
            )
        }

        val connInterval = if (idleTicks >= IDLE_BACKOFF_TICKS) {
            CONNECTIONS_IDLE_INTERVAL_MS
        } else {
            CONNECTIONS_ACTIVE_INTERVAL_MS
        }
        val needConnections = connsStatsEnabled &&
            (lastConnectionsFetchMs < 0L || (nowElapsedMs - lastConnectionsFetchMs) >= connInterval)

        return PollPlan(
            shouldPoll = true,
            fetchConfigs = needConfigs,
            fetchTraffic = true,
            fetchConnections = needConnections,
        )
    }

    /**
     * Returns the next sleep delay in milliseconds, or -1L when the worker should park on its
     * monitor lock until woken by a state change (screen on, Doze exit, reload, or stop).
     */
    fun nextDelayMs(
        baseIntervalMs: Long,
        screenInteractive: Boolean,
        deviceIdle: Boolean,
        notificationsVisible: Boolean,
        knownTun: Boolean?,
        idleTicks: Int,
    ): Long {
        if (shouldPark(screenInteractive, deviceIdle)) return -1L
        val safeBase = baseIntervalMs.coerceAtLeast(500L)
        if (!notificationsVisible) return maxOf(safeBase, HIDDEN_NOTIF_POLL_INTERVAL_MS)
        if (knownTun == false) return maxOf(safeBase, STANDBY_POLL_INTERVAL_MS)
        if (knownTun == null) return safeBase
        if (idleTicks >= IDLE_BACKOFF_TICKS) return maxOf(safeBase * 3L, IDLE_POLL_MIN_MS)
        return safeBase
    }

    fun nextIdleTicks(
        currentIdleTicks: Int,
        downRateBytes: Long,
        upRateBytes: Long,
        connectionCount: Int,
    ): Int {
        return if (downRateBytes <= 0L && upRateBytes <= 0L && connectionCount <= 0) {
            (currentIdleTicks + 1).coerceAtMost(IDLE_BACKOFF_TICKS)
        } else {
            0
        }
    }
}
