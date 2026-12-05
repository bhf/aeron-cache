package com.bhf.aeroncache.gateway.application;

import java.util.function.Consumer;

/** The subscription operations a {@link GatewayNearCacheCoordinator} drives on its owning publisher. */
interface NearCacheSubscriptions {

    /**
     * Subscribe a session to a whole cache (FULL mode) at the cluster.
     *
     * @param onSnapshotComplete called once when the snapshot ends, with whether it fully landed.
     */
    void subscribe(String sessionId, String cacheId, boolean sendSnapshot, Consumer<GatewayStreamUpdate> updates,
                   Consumer<Boolean> onSnapshotComplete);

    /** Remove a session's subscription to a cache, releasing the cluster subscription if it was the last. */
    void unsubscribe(String sessionId, String cacheId);

    /** Drop all subscription bookkeeping, without any cluster I/O. */
    void clear();

    /** The set of warm caches has changed, so the gauges that report it are stale. */
    void warmCachesChanged();
}
