package dev.calibox.android

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Pure JVM retry and non-blocking offload policy for VpnService.protect().
 *
 * The accept loop attempts protect() once on the fast path; only a failed protect() is handed off
 * to a bounded retry executor so transient TUN-rebuild failures never stall incoming requests.
 */
object SocketProtectRetry {
    val DEFAULT_RETRY_DELAYS_MS: LongArray = longArrayOf(20L, 40L, 60L, 80L)

    enum class DispatchResult {
        IMMEDIATE_SUCCESS,
        IMMEDIATE_FAILURE,
        OFFLOADED_FOR_RETRY
    }

    /**
     * Fast path for the accept loop: succeeds immediately if VPN is down or first [protect]
     * returns true. Otherwise offloads retries to [retryExecutor] without sleeping on the caller
     * thread. If the executor rejects the task, return immediate failure.
     */
    fun dispatch(
        vpnUp: () -> Boolean,
        isClosed: () -> Boolean,
        protect: () -> Boolean,
        retryExecutor: Executor,
        onRetryComplete: (Boolean) -> Unit,
        sleep: (Long) -> Unit = Thread::sleep,
        delaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS
    ): DispatchResult {
        if (isClosed()) return DispatchResult.IMMEDIATE_FAILURE
        if (!vpnUp() || attempt(protect)) return DispatchResult.IMMEDIATE_SUCCESS
        if (isClosed()) return DispatchResult.IMMEDIATE_FAILURE
        if (!vpnUp()) return DispatchResult.IMMEDIATE_FAILURE
        return try {
            retryExecutor.execute {
                val ok = protectAfterFirstFailure(vpnUp, isClosed, protect, sleep, delaysMs)
                onRetryComplete(ok)
            }
            DispatchResult.OFFLOADED_FOR_RETRY
        } catch (_: RejectedExecutionException) {
            DispatchResult.IMMEDIATE_FAILURE
        }
    }

    private fun attempt(protect: () -> Boolean): Boolean =
        try { protect() } catch (_: RuntimeException) { false }

    /** Retries [protect] with bounded short backoff after an initial failure. */
    fun protectAfterFirstFailure(
        vpnUp: () -> Boolean,
        isClosed: () -> Boolean,
        protect: () -> Boolean,
        sleep: (Long) -> Unit = Thread::sleep,
        delaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS
    ): Boolean {
        for (delay in delaysMs) {
            if (isClosed()) return false
            if (!vpnUp()) return false
            if (delay > 0L) {
                try {
                    sleep(delay)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            if (isClosed()) return false
            if (!vpnUp()) return false
            if (attempt(protect)) return true
        }
        return false
    }
}
