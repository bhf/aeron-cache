package com.bhf.aeroncache.gateway.metrics;

/**
 * Metrics for the Aeron transport gateway.
 * <p>
 * Implementations are called from the gateway's hot path, so they must not block or allocate. Session
 * callbacks may arrive from the Aeron client conductor thread, request and update callbacks from the
 * gateway ingress and cluster egress threads.
 */
public interface GatewayMetrics {

    /** A client connected to the gateway's request channel. */
    void onSessionConnected();

    /** A client disconnected from the gateway's request channel. */
    void onSessionDisconnected();

    /** A request of the given type was received from a client. */
    void onRequest(GatewayRequestType requestType);

    /** A streaming subscription update was published to a client. */
    void onStreamUpdatePublished();

    /**
     * Record the current subscription state for a cache domain ({@code cache} or {@code counters}). This is a
     * control-plane gauge update, not a hot-path call. A "subscription" is one client session on one cache;
     * "subscribers" are distinct sessions holding at least one. The internal near-cache warming session is
     * excluded.
     */
    void setSubscriptions(String domain, long wholeCacheSubscriptions, long keyedSubscriptions, long subscribers);

    /**
     * Record the current near cache state for a cache domain. A control-plane gauge update, published only when
     * the near cache is enabled. The subscriber counts are distinct client sessions (not subscriptions), and
     * {@code patchSubscribers} are those in PATCH mode, whose updates become synthetic deltas from the warm
     * copy. The internal near-cache warming session is excluded.
     */
    void setNearCache(String domain, long warmCaches, long wholeCacheSubscribers, long keyedSubscribers,
                      long patchSubscribers);

    /**
     * Record a hydrating subscription served from the warm local copy with no cluster snapshot. Called from the
     * ingress thread on the local-replay path; {@code keyed} distinguishes keyed from whole-cache.
     */
    void onNearCacheHydrationServed(String domain, boolean keyed);

    /**
     * Record a FULL subscription that rode the near cache's existing shared cluster subscription instead of
     * opening its own. No snapshot is replayed; this counts the avoided cluster subscribe. Called from the
     * ingress thread on the warm-ride path.
     */
    void onNearSubscriptionServed(String domain, boolean keyed);

    /**
     * Record one synthetic patch generated for a near-cache PATCH subscriber, called from the egress thread
     * once per subscriber per update; {@code outcome} is delta, baseline or suppressed.
     */
    void onNearPatch(String domain, NearPatchOutcome outcome);
}
