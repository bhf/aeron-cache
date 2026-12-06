package com.bhf.aeroncache.services.cache.subscription;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Tracks the near-cache priming state of each cache and serializes the concurrency around it: the atomic
 * election of a single primer for a cold cache, and the enqueue/drain of subscribers that arrive while a prime
 * is in flight. Callers supply the per-subscriber replay/fail actions; this type owns only the state and the
 * locking that makes the handoff race-free.
 */
final class NearCachePrimingTable {

    /** The outcome of classifying a cache for a hydrating whole-cache subscription. */
    enum State { READY, COLD, PRIMING }

    /** Opaque handle to a cache's in-flight prime; returned by {@link #classify} for a PRIMING cache. */
    static final class Priming {
        private volatile boolean ready;
        private final List<DeferredHydration> pending = new ArrayList<>();
    }

    /** A cache's classification, with the handle to defer against when it is {@link State#PRIMING}. */
    record Classification(State state, Priming priming) {}

    private final Map<String, Priming> byCacheId;

    /**
     * @param concurrent {@code true} to back the priming table with a {@link ConcurrentHashMap} (classification and
     *                   prime completion run on different threads); {@code false} for a plain {@link HashMap}, valid
     *                   only when a single thread (the queued cache client agent) owns every access.
     */
    NearCachePrimingTable(boolean concurrent) {
        this.byCacheId = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
    }

    /**
     * Classify a cache and, for a cold one, atomically claim it as the caller's to prime. Discovering an in-flight
     * prime and claiming a cold cache are a single putIfAbsent, so among concurrent callers exactly one gets COLD
     * and the rest get PRIMING against that primer's handle.
     */
    Classification classify(String cacheId) {
        var existing = byCacheId.get(cacheId);
        if (existing != null && existing.ready) {
            return new Classification(State.READY, null);
        }
        var claimed = byCacheId.putIfAbsent(cacheId, new Priming());
        if (claimed == null) {
            return new Classification(State.COLD, null);
        }
        if (claimed.ready) {
            // The prime completed between our get and our putIfAbsent - serve it from the ready copy.
            return new Classification(State.READY, null);
        }
        return new Classification(State.PRIMING, claimed);
    }

    /** Whether a cache's prime has completed, so a hydrating subscriber can be served the whole local copy. */
    boolean isReady(String cacheId) {
        var priming = byCacheId.get(cacheId);
        return priming != null && priming.ready;
    }

    /** Record that a cache is priming, for the up-front prime/reprime paths that do not go through {@link #classify}. */
    void startPriming(String cacheId) {
        byCacheId.putIfAbsent(cacheId, new Priming());
    }

    /**
     * Enqueue a subscriber behind an in-flight prime, or report that it should hydrate now. Serialized with
     * {@link #markReadyAndDrain} on the prime's monitor, so the subscriber is either enqueued before the drain or
     * sees the cache already ready and replays itself.
     *
     * @return true if the caller should replay the local copy now (the prime already completed).
     */
    boolean deferOrReplay(Priming priming, DeferredHydration deferred) {
        synchronized (priming) {
            if (priming.ready) {
                return true;
            }
            priming.pending.add(deferred);
            return false;
        }
    }

    /**
     * Flip a cache to ready and drain the subscribers that deferred behind the prime, invoking {@code replay} for
     * each (one failing must not stop the rest, nor escape onto the egress thread). The flip and capture of waiters
     * are under the prime's monitor so they cannot race a concurrent {@link #deferOrReplay}.
     */
    void markReadyAndDrain(String cacheId, Consumer<DeferredHydration> replay) {
        var priming = byCacheId.get(cacheId);
        if (priming == null) {
            return;
        }
        List<DeferredHydration> toReplay;
        synchronized (priming) {
            priming.ready = true;
            toReplay = new ArrayList<>(priming.pending);
            priming.pending.clear();
        }
        for (var deferred : toReplay) {
            try {
                replay.accept(deferred);
            } catch (Exception e) {
                // Keep draining the rest.
            }
        }
    }

    /**
     * Drop a cache's priming state and fail any subscribers that deferred behind the prime, invoking {@code fail}
     * for each so they can re-subscribe. Used when a prime does not complete. {@code beforeDrain} runs after the
     * state is removed but before the waiters are failed, so the caller's own cleanup (warm marker, local copy)
     * is visible to anyone the fail handlers wake, exactly as a concurrent {@link #classify} would observe it.
     */
    void rollback(String cacheId, Runnable beforeDrain, Consumer<DeferredHydration> fail) {
        var priming = byCacheId.remove(cacheId);
        beforeDrain.run();
        if (priming == null) {
            return;
        }
        List<DeferredHydration> toFail;
        synchronized (priming) {
            toFail = new ArrayList<>(priming.pending);
            priming.pending.clear();
        }
        toFail.forEach(fail);
    }

    /** Drop a cache's priming state without draining (the cache was deleted or near caching was stopped). */
    void remove(String cacheId) {
        byCacheId.remove(cacheId);
    }

    void clear() {
        byCacheId.clear();
    }
}
