package com.bhf.aeroncache.profiling.load;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;

/**
 * Issue operations at a steady target rate for a fixed window. A paced (rather than flat-out) rate keeps the
 * process under profile off its saturation point, so the capture reflects real work rather than backpressure.
 */
public final class PacedLoop {

    private PacedLoop() {
    }

    /**
     * Call {@code issue} with an increasing sequence number (from 0) at {@code ratePerSecond} for {@code seconds}.
     * A rate {@code <= 0} runs unbounded.
     *
     * @return the number of operations issued.
     */
    public static long run(long seconds, int ratePerSecond, LongConsumer issue) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        long next = start;
        long seq = 0;
        while (System.nanoTime() < deadline) {
            issue.accept(seq++);
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
        return seq;
    }

    /**
     * Call {@code issue} for every sequence number in {@code [from, to)} at {@code ratePerSecond}. A rate
     * {@code <= 0} runs unbounded.
     */
    public static void runRange(long from, long to, int ratePerSecond, LongConsumer issue) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        long next = System.nanoTime();
        for (long seq = from; seq < to; seq++) {
            issue.accept(seq);
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
    }
}
