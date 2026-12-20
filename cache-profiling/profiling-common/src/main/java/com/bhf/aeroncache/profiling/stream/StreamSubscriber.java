package com.bhf.aeroncache.profiling.stream;

/**
 * One open subscription against a streaming gateway (streaming WS or SSE), receiving updates the gateway fans
 * out. The transport-specific implementation lives in the per-gateway module; the harness only needs to count
 * what arrived and close it.
 */
public interface StreamSubscriber extends AutoCloseable {

    /** Number of stream updates received so far on this subscription. */
    long updateCount();

    @Override
    void close();
}
