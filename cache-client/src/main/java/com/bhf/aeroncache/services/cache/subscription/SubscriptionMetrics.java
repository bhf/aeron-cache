package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Micrometer wiring for a {@link CacheSubscriptionRequestPublisher}: registers the subscription gauges and
 * records the near-cache serving counters. The counters are no-ops until {@link #register} is called.
 */
final class SubscriptionMetrics {

    /** Live counts sampled by the gauges at scrape time, excluding the internal near-cache session. */
    interface Stats {
        double subscriptionCount(boolean keyed);
        double nearSubscriberCount(boolean keyed);
        double patchSubscriberCount();
        double subscriberSessionCount();
        double warmNearCacheCount();
    }

    private MeterRegistry registry;
    private String domain;

    /**
     * Register the subscription and (when near caching is enabled) near-cache gauges, sampled from {@code stats}
     * so they stay consistent with the live state. {@code stats} is held as the gauges' state object, so it must
     * outlive this registration.
     *
     * @param domain the cache domain ({@code cache} or {@code counters}), attached as the {@code domain} tag.
     */
    void register(MeterRegistry registry, String domain, boolean nearCacheEnabled, Stats stats) {
        this.registry = registry;
        this.domain = domain;
        Gauge.builder(WebGatewayMetrics.SUBSCRIPTIONS_ACTIVE, stats, s -> s.subscriptionCount(false))
                .tag("domain", domain).tag("type", "whole")
                .description("Active whole-cache subscriptions (one client session on one cache).")
                .register(registry);
        Gauge.builder(WebGatewayMetrics.SUBSCRIPTIONS_ACTIVE, stats, s -> s.subscriptionCount(true))
                .tag("domain", domain).tag("type", "keyed")
                .description("Active keyed subscriptions (one client session on specific keys of a cache).")
                .register(registry);
        Gauge.builder(WebGatewayMetrics.SUBSCRIBERS_ACTIVE, stats, Stats::subscriberSessionCount)
                .tag("domain", domain)
                .description("Distinct client sessions holding at least one subscription.")
                .register(registry);

        if (nearCacheEnabled) {
            Gauge.builder(WebGatewayMetrics.NEAR_WARM_CACHES, stats, Stats::warmNearCacheCount)
                    .tag("domain", domain)
                    .description("Caches currently kept warm in the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_SUBSCRIBERS, stats, s -> s.nearSubscriberCount(false))
                    .tag("domain", domain).tag("type", "whole")
                    .description("Distinct client sessions subscribed to whole caches served by the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_SUBSCRIBERS, stats, s -> s.nearSubscriberCount(true))
                    .tag("domain", domain).tag("type", "keyed")
                    .description("Distinct client sessions subscribed to specific keys served by the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_PATCH_SUBSCRIBERS, stats, Stats::patchSubscriberCount)
                    .tag("domain", domain)
                    .description("Distinct client sessions holding a PATCH-mode subscription served by the near cache.")
                    .register(registry);
        }
    }

    /** One hydrating subscription served from the warm local copy (snapshot replayed, no cluster snapshot). */
    void recordNearHydrationServed(boolean keyed) {
        if (registry != null) {
            registry.counter(WebGatewayMetrics.NEAR_HYDRATIONS_SERVED,
                    "domain", domain, "type", keyed ? "keyed" : "whole").increment();
        }
    }

    /** One non-hydrating subscription that rode the near cache session's subscription instead of a new one. */
    void recordNearSubscriptionServed(boolean keyed) {
        if (registry != null) {
            registry.counter(WebGatewayMetrics.NEAR_SUBSCRIPTIONS_SERVED,
                    "domain", domain, "type", keyed ? "keyed" : "whole").increment();
        }
    }

    /** One synthetic patch outcome for a near-cache PATCH subscriber ({@code delta}/{@code baseline}/etc.). */
    void recordNearPatch(String outcome) {
        if (registry != null) {
            registry.counter(WebGatewayMetrics.NEAR_PATCHES,
                    "domain", domain, "outcome", outcome).increment();
        }
    }
}
