package com.bhf.aeroncache.profiling.streamingws;

import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import okhttp3.OkHttpClient;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Opens streaming-WebSocket patch subscriptions on the {@code /api/ws/v1/cache/<id>?mode=patch} routes (and counter
 * subscriptions on {@code /api/ws/v1/counter/<id>}) over one shared OkHttp client.
 */
final class WsStreamSubscriberFactory implements StreamSubscriberFactory {

    /** Upper bound on concurrent streaming connections per host; comfortably exceeds any profiled fan-out. */
    private static final int MAX_CONCURRENT_SUBSCRIPTIONS = 4096;

    private final OkHttpClient client;
    private final String base;
    private final String countersBase;

    WsStreamSubscriberFactory(String host, int port) {
        this.client = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        // Every subscription is a long-lived websocket to the same (localhost) host that permanently holds a
        // dispatcher slot, so OkHttp's defaults (maxRequests 64, maxRequestsPerHost 5) would silently queue readers
        // beyond the per-host cap and never connect them. Lift both well above any realistic cacheCount x fan-out.
        client.dispatcher().setMaxRequests(MAX_CONCURRENT_SUBSCRIPTIONS);
        client.dispatcher().setMaxRequestsPerHost(MAX_CONCURRENT_SUBSCRIPTIONS);
        this.base = "ws://" + host + ":" + port + "/api/ws/v1/cache/";
        this.countersBase = "ws://" + host + ":" + port + "/api/ws/v1/counter/";
    }

    @Override
    public StreamSubscriber subscribePatch(String cacheId) {
        return new WsStreamSubscriber(client, base + cacheId + "?mode=patch");
    }

    @Override
    public StreamSubscriber subscribeCounters(String cacheId) {
        return new WsStreamSubscriber(client, countersBase + cacheId);
    }

    @Override
    public StreamSubscriber subscribeFull(String cacheId, boolean hydrate, Consumer<String> onAnswer) {
        return new WsStreamSubscriber(client, base + (hydrate ? "hydrate/" : "") + cacheId, onAnswer);
    }

    @Override
    public void close() {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }
}
