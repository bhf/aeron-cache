package com.bhf.aeroncache.profiling.load;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/**
 * Bounds the requests a load driver has outstanding. Paced load is open-loop: when the target serves an operation
 * slower than the offered rate, an unbounded backlog builds up (client timeouts, gateway memory, teardown crashes)
 * and the capture profiles queueing rather than work. Acquiring before each issue parks while {@link #DEFAULT_MAX}
 * requests are unanswered, so a slow operation degrades to its real throughput instead.
 *
 * <p>A healthy run never reaches the window, so it does not change normal pacing; the time spent throttled is
 * logged by {@link #logThrottling()} so a run that missed its target rate says so. Use one window for a driver's
 * lifetime: a fresh window would count answers to requests issued before it, and could drain with work still
 * queued.</p>
 */
public final class InFlightWindow {

    private static final Logger log = LogManager.getLogger(InFlightWindow.class);

    public static final int DEFAULT_MAX = 256;
    static final long STALL_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(120);

    private final String label;
    private final LongSupplier answered;
    private final long answeredBase;
    private final int max;
    private long issued;
    private long throttledNanos;

    /**
     * @param label    what is being driven, for the log line.
     * @param answered running count of requests answered (success or error).
     * @param max      the most requests allowed outstanding.
     */
    public InFlightWindow(String label, LongSupplier answered, int max) {
        this.label = label;
        this.answered = answered;
        this.answeredBase = answered.getAsLong();
        this.max = max;
    }

    public InFlightWindow(String label, LongSupplier answered) {
        this(label, answered, DEFAULT_MAX);
    }

    /** Wait until fewer than the window's maximum are outstanding, then count one more issued request. */
    public void acquire() {
        if (outstanding() >= max) {
            var start = System.nanoTime();
            var lastAnswered = answered.getAsLong();
            var lastProgress = start;
            while (outstanding() >= max) {
                LockSupport.parkNanos(50_000L);
                var now = System.nanoTime();
                var current = answered.getAsLong();
                if (current != lastAnswered) {
                    lastAnswered = current;
                    lastProgress = now;
                } else if (now - lastProgress > STALL_TIMEOUT_NANOS) {
                    throw new IllegalStateException(label + ": no response for "
                            + TimeUnit.NANOSECONDS.toSeconds(STALL_TIMEOUT_NANOS) + "s with " + outstanding()
                            + " requests outstanding");
                }
            }
            throttledNanos += System.nanoTime() - start;
        }
        issued++;
    }

    /**
     * Wait until every request issued through this window has been answered, so the target is quiescent before
     * teardown. A target still serving a backlog while its cluster shuts down can touch unmapped Aeron counters
     * and crash the JVM.
     */
    public void drain() {
        var lastAnswered = answered.getAsLong();
        var lastProgress = System.nanoTime();
        while (outstanding() > 0) {
            LockSupport.parkNanos(1_000_000L);
            var now = System.nanoTime();
            var current = answered.getAsLong();
            if (current != lastAnswered) {
                lastAnswered = current;
                lastProgress = now;
            } else if (now - lastProgress > STALL_TIMEOUT_NANOS) {
                throw new IllegalStateException(label + ": drain stalled with " + outstanding()
                        + " requests outstanding");
            }
        }
    }

    private long outstanding() {
        return issued - (answered.getAsLong() - answeredBase);
    }

    /** Log (then reset) how long issuing was held back since the last call, if at all. */
    public void logThrottling() {
        if (throttledNanos > 0) {
            log.info("{}: in-flight window ({}) throttled issuing for {} ms; the target rate was not reached",
                    label, max, TimeUnit.NANOSECONDS.toMillis(throttledNanos));
            throttledNanos = 0;
        }
    }
}
