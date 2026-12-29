package com.bhf.aeroncache.metrics;

import com.bhf.aeroncache.near.NearCacheManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Micrometer-backed metrics shared by the web edge servers (HTTP, WebSocket and SSE), registered on each
 * server's {@link MeterRegistry} and exposed on its {@code /prometheus} endpoint. The owning server is
 * identified by the registry's common {@code application} tag, so names carry no server tag.
 *
 * <p>Tags: {@code domain} is {@code cache} or {@code counters}; {@code type} is {@code whole} or {@code keyed}.
 * <ul>
 *     <li>{@value #OPERATIONS_TOTAL} - counter of client operations, tagged {@code operation}.</li>
 *     <li>{@value #SUBSCRIPTIONS_ACTIVE} (by domain, type) and {@value #SUBSCRIBERS_ACTIVE} (by domain) -
 *     gauges of active subscriptions and of distinct sessions holding one.</li>
 *     <li>The near cache metrics, present only when near caching is enabled:
 *     {@value #NEAR_WARM_CACHES} (caches kept warm); {@value #NEAR_SUBSCRIBERS} (distinct sessions, by type);
 *     {@value #NEAR_PATCH_SUBSCRIBERS} (distinct PATCH-mode sessions); {@value #NEAR_HYDRATIONS_SERVED}
 *     (hydrating subscriptions replayed from the warm copy, the near cache hit signal);
 *     {@value #NEAR_SUBSCRIPTIONS_SERVED} (non-hydrating subscriptions that rode the shared cluster
 *     subscription); and {@value #NEAR_PATCHES} (synthetic patch generations, tagged {@code outcome}:
 *     {@code delta}, {@code baseline} for a first-seen key, or {@code suppressed} for an empty delta).</li>
 * </ul>
 */
public final class WebGatewayMetrics {

    public static final String OPERATIONS_TOTAL = "aeroncache.operations.total";
    public static final String SUBSCRIPTIONS_ACTIVE = "aeroncache.subscriptions.active";
    public static final String SUBSCRIBERS_ACTIVE = "aeroncache.subscribers.active";
    public static final String NEAR_WARM_CACHES = "aeroncache.near.warm.caches";
    public static final String NEAR_SUBSCRIBERS = "aeroncache.near.subscribers";
    public static final String NEAR_HYDRATIONS_SERVED = "aeroncache.near.hydrations.served";
    public static final String NEAR_SUBSCRIPTIONS_SERVED = "aeroncache.near.subscriptions.served";
    public static final String NEAR_PATCH_SUBSCRIBERS = "aeroncache.near.patch.subscribers";
    public static final String NEAR_PATCHES = "aeroncache.near.patches";

    private final MeterRegistry registry;
    // Looking a counter up in the registry allocates its tags and id every time
    private final Map<String, Counter> operationCounters = new ConcurrentHashMap<>();

    public WebGatewayMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** The registry these metrics are registered on, for wiring subscription gauges. */
    public MeterRegistry registry() {
        return registry;
    }

    /** Count one serviced operation. */
    public void recordOperation(String operation) {
        var counter = operationCounters.get(operation);
        if (counter == null) {
            counter = operationCounters.computeIfAbsent(operation, name -> registry.counter(OPERATIONS_TOTAL, "operation", name));
        }
        counter.increment();
    }

    /**
     * Register the {@value #NEAR_WARM_CACHES} gauge for a near cache store, sampled at scrape time. Used by the
     * request/response HTTP near cache, whose warmth is tracked in a {@link NearCacheManager}.
     */
    public void registerNearWarmCaches(String domain, NearCacheManager<?> nearCacheManager) {
        Gauge.builder(NEAR_WARM_CACHES, nearCacheManager, m -> m.cacheIds().size())
                .tag("domain", domain)
                .description("Caches currently kept warm in the near cache.")
                .register(registry);
    }
}
