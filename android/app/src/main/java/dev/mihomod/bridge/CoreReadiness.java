package dev.mihomod.bridge;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Bounded readiness for each child launch, independently of how long the child lives. */
public final class CoreReadiness {
    private CoreReadiness() {}

    public static boolean await(Process process, BooleanSupplier ready,
            BooleanSupplier active, long timeoutMs) throws InterruptedException, TimeoutException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (active.getAsBoolean() && process.isAlive()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new TimeoutException("Core controller readiness timed out");
            if (ready.getAsBoolean()) return true;
            process.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(300)), TimeUnit.NANOSECONDS);
        }
        return false;
    }
}
