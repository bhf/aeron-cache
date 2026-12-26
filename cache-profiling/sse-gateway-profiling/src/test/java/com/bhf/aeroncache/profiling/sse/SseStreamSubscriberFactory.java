package com.bhf.aeroncache.profiling.sse;

import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import okhttp3.OkHttpClient;
import okhttp3.sse.EventSource;
import okhttp3.sse.EventSources;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Opens SSE patch subscriptions on the {@code /api/sse/v1/cache/<id>?mode=patch} routes via one shared OkHttp
 * client and SSE event-source factory.
 */
final class SseStreamSubscriberFactory implements StreamSubscriberFactory {

    /** Upper bound on concurrent streaming connections per host; comfortably exceeds any profiled fan-out. */
    private static final int MAX_CONCURRENT_SUBSCRIPTIONS = 4096;

    private final OkHttpClient client;
    private final EventSource.Factory factory;
    private final String base;
    private final String multiBase;
    private final String countersBase;
    private final String countersMultiBase;

    SseStreamSubscriberFactory(String host, int port) {
        this.client = new OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        // Every subscription is a long-lived streaming call to the same (localhost) host that permanently holds a
        // dispatcher slot, so OkHttp's defaults (maxRequests 64, maxRequestsPerHost 5) would silently queue readers
        // beyond the per-host cap and never connect them. Lift both well above any realistic cacheCount x fan-out.
        client.dispatcher().setMaxRequests(MAX_CONCURRENT_SUBSCRIPTIONS);
        client.dispatcher().setMaxRequestsPerHost(MAX_CONCURRENT_SUBSCRIPTIONS);
        this.factory = EventSources.createFactory(client);
        this.base = "http://" + host + ":" + port + "/api/sse/v1/cache/";
        this.multiBase = "http://" + host + ":" + port + "/api/sse/v1/caches/";
        this.countersBase = "http://" + host + ":" + port + "/api/sse/v1/counter/";
        this.countersMultiBase = "http://" + host + ":" + port + "/api/sse/v1/counters/";
    }

    @Override
    public StreamSubscriber subscribeCounters(String cacheId) {
        return new SseStreamSubscriber(factory, countersBase + cacheId);
    }

    @Override
    public StreamSubscriber subscribeFull(String cacheId, boolean hydrate, Consumer<String> onAnswer) {
        return new SseStreamSubscriber(factory, base + (hydrate ? "hydrate/" : "") + cacheId, onAnswer);
    }

    @Override
    public StreamSubscriber subscribe(FanoutSpec.Group group, FanoutSpec fanout) {
        var multi = StreamSubscriberFactory.isMulti(group);
        var prefix = fanout.counters() ? (multi ? countersMultiBase : countersBase) : (multi ? multiBase : base);
        return new SseStreamSubscriber(factory, prefix + StreamSubscriberFactory.fanoutPath(group, fanout.patch()));
    }

    @Override
    public void close() {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }
}
