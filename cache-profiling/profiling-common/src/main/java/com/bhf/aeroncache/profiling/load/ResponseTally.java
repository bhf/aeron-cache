package com.bhf.aeroncache.profiling.load;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Counts command responses by status over a drive window, so a profile can prove it measured the operations it
 * meant to rather than a gateway's (much cheaper) error path. The lifecycle presets are built so every operation
 * should succeed; a run whose non-success share exceeds {@link #MAX_NON_SUCCESS_SHARE} is failed. A small share is
 * tolerated for legitimate timing noise (e.g. a short TTL that has not quite expired when its key comes round).
 */
public final class ResponseTally {

    private static final Logger log = LogManager.getLogger(ResponseTally.class);

    /** Largest tolerated fraction of non-success responses before the profile is failed. */
    public static final double MAX_NON_SUCCESS_SHARE = 0.05;

    private final Map<String, LongAdder> byStatus = new ConcurrentHashMap<>();
    private volatile boolean recording;

    /** Clear the counts and start recording responses. */
    public void start() {
        byStatus.clear();
        recording = true;
    }

    /** Stop recording; responses arriving afterwards are ignored. */
    public void stop() {
        recording = false;
    }

    /** Record one response's status (e.g. {@code SUCCESS}, {@code UNKNOWN_KEY}, or an HTTP code). */
    public void record(String status) {
        if (recording) {
            byStatus.computeIfAbsent(status, k -> new LongAdder()).increment();
        }
    }

    /**
     * Log the status breakdown for {@code label} and fail if the non-success share is above the threshold.
     *
     * @param successStatus the status that counts as success (e.g. {@code SUCCESS}, {@code 200}).
     */
    public void assertHealthy(String label, String successStatus) {
        var counts = new TreeMap<String, Long>();
        byStatus.forEach((status, n) -> counts.put(status, n.sum()));
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long ok = counts.getOrDefault(successStatus, 0L);
        log.info("{} responses by status: {} ({} total)", label, counts, total);
        if (total == 0) {
            throw new IllegalStateException(label + ": no responses observed - the load never reached the target");
        }
        double nonSuccess = (double) (total - ok) / total;
        if (nonSuccess > MAX_NON_SUCCESS_SHARE) {
            throw new IllegalStateException(String.format(
                    "%s: %.1f%% of responses were not %s (limit %.0f%%): %s - the profile would measure the error "
                            + "path, not the operations", label, nonSuccess * 100, successStatus,
                    MAX_NON_SUCCESS_SHARE * 100, counts));
        }
    }
}
