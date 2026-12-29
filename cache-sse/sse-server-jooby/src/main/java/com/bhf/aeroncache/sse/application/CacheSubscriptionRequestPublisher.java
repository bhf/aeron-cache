package com.bhf.aeroncache.sse.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.CacheResponseBytesMapObservers;
import lombok.extern.log4j.Log4j2;

/**
 * SSE-flavoured {@link com.bhf.aeroncache.services.cache.subscription.CacheSubscriptionRequestPublisher}.
 * All subscription machinery lives in the shared base; this subclass only adapts the SSE lifecycle
 * callbacks ({@link SSEStatusHandler}) onto the base's session removal.
 */
@Log4j2
public class CacheSubscriptionRequestPublisher<I extends Reusable, K extends Reusable, V extends Reusable>
        extends com.bhf.aeroncache.services.cache.subscription.CacheSubscriptionRequestPublisher<I, K, V>
        implements SSEStatusHandler {

    /** Session id for the internal near cache subscription on the SSE interface. */
    private static final String NEAR_CACHE_SESSION_ID = "sse-near-cache";

    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher) {
        super(rbPublisher);
    }

    /**
     * @param rbPublisher      the request publisher.
     * @param nearCacheManager the local near cache to warm and hydrate from, or {@code null} to disable.
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager) {
        super(rbPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID);
    }

    /**
     * @param rbPublisher      the request publisher.
     * @param nearCacheManager the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param concurrent       {@code false} when the queued cache client agent owns every access (single-threaded),
     *                         so the subscription, observer and near-cache structures drop to non-concurrent ones.
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             boolean concurrent) {
        super(rbPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID, concurrent,
                new CacheResponseBytesMapObservers<>(concurrent));
    }

    @Override
    public void handleSSEError(AeronCache cluster, String requestId, String sseSessionId) {
        removeSession(cluster, requestId, sseSessionId);
    }

    @Override
    public void handleSSEClosed(AeronCache cluster, String requestId, String sseSessionId) {
        removeSession(cluster, requestId, sseSessionId);
    }
}
