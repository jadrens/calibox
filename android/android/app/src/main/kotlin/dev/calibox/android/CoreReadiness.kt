package dev.calibox.android

import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.BooleanSupplier
import kotlin.math.min

/** Bounded readiness for each child launch, independently of how long the child lives.  */
object CoreReadiness {
    @Throws(InterruptedException::class, TimeoutException::class)
    fun await(
        process: Process, ready: BooleanSupplier,
        active: BooleanSupplier, timeoutMs: Long
    ): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var pollMs = 50L
        while (active.getAsBoolean() && process.isAlive()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw TimeoutException("Core controller readiness timed out")
            if (ready.getAsBoolean()) return true
            process.waitFor(min(remaining, TimeUnit.MILLISECONDS.toNanos(pollMs)), TimeUnit.NANOSECONDS)
            if (pollMs < 200L) pollMs = min(200L, pollMs * 2)
        }
        return false
    }
}
