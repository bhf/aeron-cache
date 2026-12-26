package com.bhf.aeroncache.profiling.stream;

import java.util.function.Consumer;

/**
 * Opens whole-cache patch (or counter) subscriptions against a streaming gateway. The per-gateway module supplies the
 * transport (streaming websocket or SSE) and knows its own URL scheme; the harness just asks for one
 * subscription per cache. Closing the factory releases the shared transport client.
 */
public interface StreamSubscriberFactory extends AutoCloseable {

    /** Open a whole-cache patch subscription on {@code cacheId}. */
    StreamSubscriber subscribePatch(String cacheId);

    /** Open a whole-cache subscription on the counter cache {@code cacheId}. */
    StreamSubscriber subscribeCounters(String cacheId);

    /**
     * Open a whole-cache FULL subscription on {@code cacheId}, with a snapshot of the cache's current entries when
     * {@code hydrate}. {@code onAnswer} is called once: with {@code SUCCESS} when the gateway acknowledges the
     * subscription, or with a failure status if the connection fails first.
     */
    StreamSubscriber subscribeFull(String cacheId, boolean hydrate, Consumer<String> onAnswer);

    @Override
    void close();
}
