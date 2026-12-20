package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.StreamingUpdate;

import java.util.function.Consumer;

/**
 * A whole-cache FULL subscriber that arrived mid-prime. It already rides the shared cluster subscription
 * for live updates; this records what is needed to replay the initial snapshot (or to fail it).
 */
final class DeferredHydration {
    final String cacheId;
    final String requestId;
    final Consumer<StreamingUpdate> consumer;
    final Consumer<Void> failureHandler;

    DeferredHydration(String cacheId, String requestId, Consumer<StreamingUpdate> consumer,
                      Consumer<Void> failureHandler) {
        this.cacheId = cacheId;
        this.requestId = requestId;
        this.consumer = consumer;
        this.failureHandler = failureHandler;
    }
}
