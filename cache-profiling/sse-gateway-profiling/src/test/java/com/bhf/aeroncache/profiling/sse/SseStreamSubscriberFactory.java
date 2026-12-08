package com.bhf.aeroncache.profiling.sse;

import com.bhf.aeroncache.profiling.StreamSubscriber;
import com.bhf.aeroncache.profiling.StreamSubscriberFactory;
import okhttp3.OkHttpClient;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSources;

import java.util.concurrent.TimeUnit;

/**
 * Opens SSE patch subscriptions on the {@code /api/sse/v1/cache/<id>?mode=patch} routes via one shared OkHttp
 * client and SSE event-source factory.
 */
final class SseStreamSubscriberFactory implements StreamSubscriberFactory {

    private final OkHttpClient client;
    private final EventSource.Factory factory;
    private final String base;

    SseStreamSubscriberFactory(String host, int port) {
        this.client = new OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        this.factory = EventSources.createFactory(client);
        this.base = "http://" + host + ":" + port + "/api/sse/v1/cache/";
    }

    @Override
    public StreamSubscriber subscribePatch(String cacheId) {
        return new SseStreamSubscriber(factory, base + cacheId + "?mode=patch");
    }

    @Override
    public void close() {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }
}
