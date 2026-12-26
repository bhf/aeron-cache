package com.bhf.aeroncache.profiling.load;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/**
 * Blocks until a seed's responses have all come back, so nothing that depends on the seeded state (e.g. a counter
 * increment needing its counter to exist) can race ahead of it on another connection.
 */
public final class SeedBarrier {

    private SeedBarrier() {
    }

    /**
     * Wait until {@code responses} reaches {@code target}.
     *
     * @throws IllegalStateException if it does not within {@code timeoutSeconds}.
     */
    public static void await(LongSupplier responses, long target, long timeoutSeconds, String what) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (responses.getAsLong() < target) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(what + ": only " + responses.getAsLong() + " of " + target
                        + " seed responses arrived within " + timeoutSeconds + "s");
            }
            LockSupport.parkNanos(5_000_000L);
        }
    }
}
