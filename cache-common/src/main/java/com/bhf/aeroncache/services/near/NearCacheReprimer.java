package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.AeronCache;

import java.util.Set;

/**
 * A subscription publisher that keeps a local near cache warm and can re-establish it after the backend
 * cluster connection has been lost and restored.
 *
 * <p>When the connection drops the near cache's local copies are stale (updates were missed while down), and
 * on reconnect the fresh cluster connection holds no server-side subscriptions, so the local copies must be
 * cleared and re-hydrated from scratch. {@link NearCacheReconnectCoordinator} drives that flow across the
 * publishers of a gateway: it {@link #clearNearCacheState() clears} them on disconnect and
 * {@link #reprimeNearCache(AeronCache, String, Runnable) re-primes} the previously-warm caches on reconnect,
 * holding the gateway "not ready" until every re-prime's hydration snapshot has fully landed.</p>
 */
public interface NearCacheReprimer {

    /**
     * Whether a near cache is configured on this publisher. When false the other methods are no-ops and
     * {@link #warmNearCaches()} is empty.
     *
     * @return true if near caching is enabled.
     */
    boolean isNearCacheEnabled();

    /**
     * The caches currently kept warm in the near cache. Captured on disconnect so they can be re-primed on
     * reconnect.
     *
     * @return a snapshot of the warm cache IDs.
     */
    Set<String> warmNearCaches();

    /**
     * Drop all near cache state to a cold slate: local copies, the warm-set, and the cluster/client
     * subscription bookkeeping. Pure local state - no cluster I/O, since on disconnect the old subscriptions
     * are already gone server-side. Must be called on the near cache's writer thread (the cluster egress
     * thread), so it does not race live near-cache updates.
     */
    void clearNearCacheState();

    /**
     * Re-prime a single cache after reconnect: subscribe the internal near-cache session for a fresh
     * hydration snapshot that repopulates the local copy, and keep it warm for live updates thereafter.
     *
     * <p>{@code onComplete} is invoked exactly once, on the cluster egress thread, when the hydration snapshot
     * has been fully delivered (its end-of-batch marker) or the subscribe terminates without one (error or an
     * unexpected duplicate). It never fires synchronously within this call. The coordinator uses it to know
     * when every cache is warm again.</p>
     *
     * @param cluster    the cluster to subscribe against.
     * @param cacheId    the cache to re-prime.
     * @param onComplete run once when this cache's hydration has completed (or terminated).
     * @return true if a re-prime was started (and {@code onComplete} will be invoked), false if near caching
     *         is disabled.
     */
    boolean reprimeNearCache(AeronCache cluster, String cacheId, Runnable onComplete);
}
