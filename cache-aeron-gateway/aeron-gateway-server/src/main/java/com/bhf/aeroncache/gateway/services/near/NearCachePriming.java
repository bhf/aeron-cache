package com.bhf.aeroncache.gateway.services.near;



import com.bhf.aeroncache.gateway.model.DeferredHydration;

import java.util.ArrayList;
import java.util.List;

/**
 * One cache's prime: whether it has landed and, until then, the subscribers waiting to be hydrated when it
 * does. Every access is on the single gateway agent thread - deferring while handling a subscribe, marking
 * ready while decoding the prime's snapshot result - so a subscriber is either queued before the drain or
 * sees the cache ready and hydrates itself, with no synchronization needed.
 */
public final class NearCachePriming {
    private boolean ready;
    private final List<DeferredHydration> pending = new ArrayList<>();

    public boolean isReady() {
        return ready;
    }

    /** Queue a subscriber for hydration when the prime lands; returns false, without queueing, if it has. */
    public boolean deferUnlessReady(DeferredHydration deferred) {
        if (ready) {
            return false;
        }
        pending.add(deferred);
        return true;
    }

    public List<DeferredHydration> markReady() {
        ready = true;
        return drainPending();
    }

    public List<DeferredHydration> drainPending() {
        var drained = List.copyOf(pending);
        pending.clear();
        return drained;
    }
}
