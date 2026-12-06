package com.bhf.aeroncache.gateway.services.near;



import com.bhf.aeroncache.gateway.model.DeferredHydration;

import java.util.ArrayList;
import java.util.List;

/**
 * One cache's prime: whether it has landed and, until then, the subscribers waiting to be hydrated when it
 * does. Deferring (ingress thread) and marking ready (egress thread) share the monitor, so a subscriber is
 * either queued before the drain or sees the cache ready and hydrates itself.
 */
public final class NearCachePriming {
    private volatile boolean ready;
    private final List<DeferredHydration> pending = new ArrayList<>();

    public boolean isReady() {
        return ready;
    }

    /** Queue a subscriber for hydration when the prime lands; returns false, without queueing, if it has. */
    public synchronized boolean deferUnlessReady(DeferredHydration deferred) {
        if (ready) {
            return false;
        }
        pending.add(deferred);
        return true;
    }

    public synchronized List<DeferredHydration> markReady() {
        ready = true;
        return drainPending();
    }

    public synchronized List<DeferredHydration> drainPending() {
        var drained = List.copyOf(pending);
        pending.clear();
        return drained;
    }
}
