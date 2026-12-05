package com.bhf.aeroncache.gateway.application;

import java.util.ArrayList;
import java.util.List;

/**
 * One cache's prime: whether it has landed and, until then, the subscribers waiting to be hydrated when it
 * does. Deferring (ingress thread) and marking ready (egress thread) share the monitor, so a subscriber is
 * either queued before the drain or sees the cache ready and hydrates itself.
 */
final class NearCachePriming {
    private volatile boolean ready;
    private final List<DeferredHydration> pending = new ArrayList<>();

    boolean isReady() {
        return ready;
    }

    /** Queue a subscriber for hydration when the prime lands; returns false, without queueing, if it has. */
    synchronized boolean deferUnlessReady(DeferredHydration deferred) {
        if (ready) {
            return false;
        }
        pending.add(deferred);
        return true;
    }

    synchronized List<DeferredHydration> markReady() {
        ready = true;
        return drainPending();
    }

    synchronized List<DeferredHydration> drainPending() {
        var drained = List.copyOf(pending);
        pending.clear();
        return drained;
    }
}
