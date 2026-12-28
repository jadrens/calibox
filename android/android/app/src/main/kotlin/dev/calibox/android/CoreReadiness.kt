package dev.calibox.android

import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.BooleanSupplier
import kotlin.math.min

/** Bounded readiness for each child launch, independently of how long the child lives.  */
object CoreReadiness {
    private const val MAX_EXTENDED_TIMEOUT_MS = 600_000L
    private const val PROGRESS_EXTENSION_MS = 60_000L

    @Throws(InterruptedException::class, TimeoutException::class)
    fun await(
        process: Process,
        ready: BooleanSupplier,
        active: BooleanSupplier,
        timeoutMs: Long
    ): Boolean = await(process, ready, active, timeoutMs, BooleanSupplier { false })

    @Throws(InterruptedException::class, TimeoutException::class)
    fun await(
        process: Process,
        ready: BooleanSupplier,
        active: BooleanSupplier,
        timeoutMs: Long,
        downloading: BooleanSupplier
    ): Boolean {
        val started = System.nanoTime()
        val hardCap = started + TimeUnit.MILLISECONDS.toNanos(maxOf(timeoutMs, MAX_EXTENDED_TIMEOUT_MS))
        var deadline = started + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var pollMs = 50L
        while (active.getAsBoolean() && process.isAlive()) {
            if (downloading.getAsBoolean()) {
                val extended = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PROGRESS_EXTENSION_MS)
                deadline = min(hardCap, maxOf(deadline, extended))
            }
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw TimeoutException("Core controller readiness timed out")
            if (ready.getAsBoolean()) return true
            process.waitFor(min(remaining, TimeUnit.MILLISECONDS.toNanos(pollMs)), TimeUnit.NANOSECONDS)
            if (pollMs < 200L) pollMs = min(200L, pollMs * 2)
        }
        return false
    }
}
