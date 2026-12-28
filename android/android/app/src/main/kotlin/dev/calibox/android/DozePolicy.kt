package dev.calibox.android

/**
 * Tracks Android Doze (PowerManager.isDeviceIdleMode) transitions for VpnCoreService.
 *
 * While in Doze, non-essential periodic maintenance (log rotation wakeups) slows down and skips
 * rotation I/O; upon exiting Doze, a debounced network recovery signal is emitted so the core
 * flushes stale DNS/UDP state via POST /network/changed.
 */
internal class DozePolicy(initialIdle: Boolean = false) {
    data class Transition(
        val enteredDoze: Boolean,
        val exitedDoze: Boolean,
        val triggerNetworkRecovery: Boolean,
    )

    private var idle: Boolean = initialIdle
    private var lastRecoveryAtMs: Long = Long.MIN_VALUE

    fun isIdle(): Boolean = idle

    fun onDeviceIdleChanged(
        nowIdle: Boolean,
        nowElapsedMs: Long,
        coreReady: Boolean,
    ): Transition {
        val entered = !idle && nowIdle
        val exited = idle && !nowIdle
        idle = nowIdle
        val canRecover = exited &&
            coreReady &&
            (lastRecoveryAtMs == Long.MIN_VALUE || (nowElapsedMs - lastRecoveryAtMs) >= RECOVERY_DEBOUNCE_MS)
        if (canRecover) {
            lastRecoveryAtMs = nowElapsedMs
        }
        return Transition(
            enteredDoze = entered,
            exitedDoze = exited,
            triggerNetworkRecovery = canRecover,
        )
    }

    fun logRotateWaitMs(): Long {
        return if (idle) LOG_ROTATE_DOZE_MS else LOG_ROTATE_ACTIVE_MS
    }

    fun shouldRotateLog(): Boolean = !idle

    companion object {
        const val LOG_ROTATE_ACTIVE_MS: Long = 60_000L
        const val LOG_ROTATE_DOZE_MS: Long = 300_000L
        const val RECOVERY_DEBOUNCE_MS: Long = 2_000L
    }
}
