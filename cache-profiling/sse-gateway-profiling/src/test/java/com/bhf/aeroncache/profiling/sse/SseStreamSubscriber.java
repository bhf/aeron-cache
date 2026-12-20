package com.bhf.aeroncache.profiling.sse;

import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSourceListener;

import java.util.concurrent.atomic.AtomicLong;

/**
 * One SSE subscription: the subscription is encoded in the connect URL, and every streamed data event is
 * counted (the initial {@code subscribed} readiness event is not an update). Runs in the (unprofiled)
 * orchestrator.
 */
final class SseStreamSubscriber implements StreamSubscriber {

    private static final String SUBSCRIBED_ACK = "subscribed";

    private final AtomicLong updates = new AtomicLong();
    private final EventSource eventSource;

    SseStreamSubscriber(EventSource.Factory factory, String url) {
        this.eventSource = factory.newEventSource(new Request.Builder().url(url).build(), new EventSourceListener() {
            @Override
            public void onEvent(EventSource source, String id, String type, String data) {
                if (!SUBSCRIBED_ACK.equals(type)) {
                    updates.incrementAndGet();
                }
            }

            @Override
            public void onFailure(EventSource source, Throwable t, Response response) {
                // Non-fatal for a profiling run; the aggregate update count still reflects what streamed.
            }
        });
    }

    @Override
    public long updateCount() {
        return updates.get();
    }

    @Override
    public void close() {
        eventSource.cancel();
    }
}
