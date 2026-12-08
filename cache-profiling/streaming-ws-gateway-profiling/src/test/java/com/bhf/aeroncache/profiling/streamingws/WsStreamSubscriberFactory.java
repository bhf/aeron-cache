package com.bhf.aeroncache.profiling.streamingws;

import com.bhf.aeroncache.profiling.StreamSubscriber;
import com.bhf.aeroncache.profiling.StreamSubscriberFactory;
import okhttp3.OkHttpClient;

import java.util.concurrent.TimeUnit;

/**
 * Opens streaming-WebSocket patch subscriptions on the {@code /api/ws/v1/cache/<id>?mode=patch} routes over one
 * shared OkHttp client.
 */
final class WsStreamSubscriberFactory implements StreamSubscriberFactory {

    private final OkHttpClient client;
    private final String base;

    WsStreamSubscriberFactory(String host, int port) {
        this.client = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        this.base = "ws://" + host + ":" + port + "/api/ws/v1/cache/";
    }

    @Override
    public StreamSubscriber subscribePatch(String cacheId) {
        return new WsStreamSubscriber(client, base + cacheId + "?mode=patch");
    }

    @Override
    public void close() {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }
}
