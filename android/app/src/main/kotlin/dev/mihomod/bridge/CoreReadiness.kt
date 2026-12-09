package dev.mihomod.bridge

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
        while (active.getAsBoolean() && process.isAlive()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw TimeoutException("Core controller readiness timed out")
            if (ready.getAsBoolean()) return true
            process.waitFor(min(remaining, TimeUnit.MILLISECONDS.toNanos(300)), TimeUnit.NANOSECONDS)
        }
        return false
    }
}
