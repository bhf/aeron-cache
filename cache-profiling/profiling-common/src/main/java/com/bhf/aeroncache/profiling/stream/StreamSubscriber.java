package com.bhf.aeroncache.profiling.stream;

/**
 * One open subscription against a streaming gateway (streaming WS or SSE), receiving updates the gateway fans
 * out. The transport-specific implementation lives in the per-gateway module; the harness only needs to count
 * what arrived and close it.
 */
public interface StreamSubscriber extends AutoCloseable {

    /** Number of stream updates received so far on this subscription. */
    long updateCount();

    /**
     * Wait up to {@code timeoutMillis} for the subscription to be acknowledged or to fail. Subscriptions opened
     * without an answer callback are treated as answered.
     *
     * @return whether it was answered in time.
     */
    default boolean awaitAnswer(long timeoutMillis) {
        return true;
    }

    @Override
    void close();
}
