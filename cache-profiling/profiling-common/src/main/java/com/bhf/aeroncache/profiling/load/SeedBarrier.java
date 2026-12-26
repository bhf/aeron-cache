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

    /** Floor for {@link #timeoutSeconds}. */
    public static final long MIN_TIMEOUT_SECONDS = 120;

    /** A wait budget for a seed of {@code ops} operations issued at {@code ratePerSecond}: three times nominal. */
    public static long timeoutSeconds(long ops, int ratePerSecond) {
        var nominal = ratePerSecond > 0 ? ops / ratePerSecond : 0;
        return Math.max(MIN_TIMEOUT_SECONDS, nominal * 3 + 60);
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
