package dev.calibox.android

/**
 * Pure JVM decision logic for Quick Settings tile active refresh deduplication, visual state,
 * and lock-screen unlock enforcement.
 */
object TileStatePolicy {
    enum class ClickAction {
        UNLOCK_AND_RUN,
        RUN_IMMEDIATELY
    }

    enum class VisualState {
        ACTIVE,
        INACTIVE,
        UNAVAILABLE
    }

    /**
     * Discrete tile state snapshot. Deliberately excludes per-second uptime strings, traffic rates,
     * and connection counts so active tile refresh only fires on real state transitions.
     */
    data class Snapshot(
        val serviceRunning: Boolean,
        val vpnMode: Boolean,
        val tunEnabled: Boolean?,
        val phaseId: Int,
        val pending: Boolean
    )

    fun shouldRefresh(previous: Snapshot?, current: Snapshot): Boolean {
        return previous != current
    }

    fun clickAction(isLocked: Boolean): ClickAction {
        return if (isLocked) ClickAction.UNLOCK_AND_RUN else ClickAction.RUN_IMMEDIATELY
    }

    fun visualState(
        available: Boolean,
        vpnMode: Boolean,
        tunEnabled: Boolean?,
        pending: Boolean
    ): VisualState {
        if (pending) return VisualState.UNAVAILABLE
        if (!available) return if (vpnMode) VisualState.INACTIVE else VisualState.UNAVAILABLE
        return if (tunEnabled == true) VisualState.ACTIVE else VisualState.INACTIVE
    }
}
