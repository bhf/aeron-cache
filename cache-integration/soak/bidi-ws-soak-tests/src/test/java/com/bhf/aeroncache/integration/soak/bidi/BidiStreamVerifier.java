package com.bhf.aeroncache.integration.soak.bidi;

import com.bhf.aeroncache.integration.soak.bidi.BidiSoakClient.StreamUpdate;
import com.bhf.aeroncache.integration.soak.common.SoakReport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;

/**
 * Collects and verifies the events the bidi {@code subscriber} socket receives against a round's
 * {@link Expectations}. Every collection is a two-sided assertion: it waits for exactly the expected number of
 * events (failing on timeout) and then grace-polls to prove no <em>extra</em> event arrives. Hydration replays are
 * compared per cache as an unordered multiset (snapshot order is not guaranteed); live streams are compared in
 * order, position by position.
 */
final class BidiStreamVerifier {

    private static final long PARK_NANOS = 50_000L;
    private static final long GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(300);

    private final BidiSoakClient subscriber;
    private final Runnable healthCheck;
    private final Function<String, AssertionError> fail;
    private final SoakReport report;
    private final long opTimeoutNanos;
    private final int opTimeoutSeconds;

    BidiStreamVerifier(BidiSoakClient subscriber, Runnable healthCheck, Function<String, AssertionError> fail,
                       SoakReport report, long opTimeoutNanos, int opTimeoutSeconds) {
        this.subscriber = subscriber;
        this.healthCheck = healthCheck;
        this.fail = fail;
        this.report = report;
        this.opTimeoutNanos = opTimeoutNanos;
        this.opTimeoutSeconds = opTimeoutSeconds;
    }

    void verifyHydration(Expectations expected) {
        var got = collect(expected.caches(), expected.total(), "hydration");
        for (var cache : expected.caches()) {
            var expectedSigs = new TreeMap<String, Integer>();
            expected.forCache(cache).forEach(ev -> expectedSigs.merge(ev.sig(), 1, Integer::sum));
            var gotSigs = new TreeMap<String, Integer>();
            got.getOrDefault(cache, List.of()).forEach(u -> gotSigs.merge(ExpectedEvent.sig(u), 1, Integer::sum));
            if (!expectedSigs.equals(gotSigs)) {
                throw fail.apply("hydration mismatch for " + cache + ": expected " + expectedSigs + " got " + gotSigs);
            }
        }
        report.recordVerification();
    }

    void verifyLiveOrdered(Expectations expected) {
        var got = collect(expected.caches(), expected.total(), "live stream");
        for (var cache : expected.caches()) {
            var exp = expected.forCache(cache);
            var rec = got.getOrDefault(cache, List.of());
            if (exp.size() != rec.size()) {
                throw fail.apply("stream event count mismatch for " + cache + ": expected " + exp.size()
                        + " " + exp + " but received " + rec.size() + " " + render(rec));
            }
            for (int i = 0; i < exp.size(); i++) {
                if (!exp.get(i).matches(rec.get(i))) {
                    throw fail.apply("stream event mismatch for " + cache + " at index " + i
                            + ": expected " + exp.get(i) + " but received " + render(List.of(rec.get(i))));
                }
            }
        }
    }

    /** Grace-polls the subscription and fails if any event arrives for one of the given caches. */
    void assertSilence(Set<String> caches, String what) {
        var graceDeadline = System.nanoTime() + GRACE_NANOS;
        while (System.nanoTime() < graceDeadline) {
            var u = subscriber.streamUpdates.poll();
            if (u == null) {
                LockSupport.parkNanos(PARK_NANOS);
                continue;
            }
            if (caches.contains(u.cacheId())) {
                throw fail.apply(what + ": " + u);
            }
        }
    }

    /**
     * Collects exactly {@code totalExpected} stream updates for the subscription across the given caches, then
     * grace-polls to prove no <em>extra</em> event arrives (the negative half of the assertion). Each round uses
     * freshly created unique caches and drains the queue first, so any event for one of them belongs to this
     * round; foreign/residual events are ignored.
     */
    private Map<String, List<StreamUpdate>> collect(Set<String> caches, int totalExpected, String what) {
        var got = new HashMap<String, List<StreamUpdate>>();
        caches.forEach(c -> got.put(c, new ArrayList<>()));
        int count = 0;
        var deadline = System.nanoTime() + opTimeoutNanos;
        while (count < totalExpected) {
            var u = subscriber.streamUpdates.poll();
            if (u == null) {
                healthCheck.run();
                if (System.nanoTime() > deadline) {
                    throw fail.apply("timed out after " + opTimeoutSeconds + "s awaiting " + what
                            + " events: got " + count + "/" + totalExpected + " " + renderAll(got));
                }
                LockSupport.parkNanos(PARK_NANOS);
                continue;
            }
            var bucket = got.get(u.cacheId());
            if (bucket == null) {
                continue;
            }
            bucket.add(u);
            count++;
        }
        var graceDeadline = System.nanoTime() + GRACE_NANOS;
        while (System.nanoTime() < graceDeadline) {
            var u = subscriber.streamUpdates.poll();
            if (u == null) {
                LockSupport.parkNanos(PARK_NANOS);
                continue;
            }
            if (got.containsKey(u.cacheId())) {
                throw fail.apply(what + ": unexpected extra stream event after collecting " + count + "/" + totalExpected
                        + " " + renderAll(got) + ": " + u);
            }
        }
        return got;
    }

    private static String render(List<StreamUpdate> updates) {
        var sb = new StringBuilder("[");
        for (var u : updates) {
            sb.append(u.eventType()).append('(').append(u.key()).append('=').append(u.value()).append(") ");
        }
        return sb.append(']').toString();
    }

    private static String renderAll(Map<String, List<StreamUpdate>> got) {
        var sb = new StringBuilder();
        got.forEach((k, v) -> sb.append(k).append("->").append(render(v)).append(' '));
        return sb.toString();
    }
}
