package com.bhf.aeroncache.profiling.stream;

/**
 * Opens whole-cache patch subscriptions against a streaming gateway. The per-gateway module supplies the
 * transport (streaming websocket or SSE) and knows its own URL scheme; the harness just asks for one
 * subscription per cache. Closing the factory releases the shared transport client.
 */
public interface StreamSubscriberFactory extends AutoCloseable {

    /** Open a whole-cache patch subscription on {@code cacheId}. */
    StreamSubscriber subscribePatch(String cacheId);

    @Override
    void close();
}
