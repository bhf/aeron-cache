package com.bhf.aeroncache.integration.countermetrics;

import com.bhf.aeroncache.integration.metrics.PrometheusMetrics;
import com.bhf.aeroncache.integration.snapshot.ClusterToolsMetricsHarness;
import com.bhf.aeroncache.integration.snapshot.ClusterToolsMetricsHarness.LiveMetricsCluster;
import org.awaitility.Awaitility;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end coverage for the cache subscription-service counters (Aeron counter type 2200). The cluster's
 * subscription service registers {@code AeronCache-Subscriptions-cache-&lt;Event&gt;-node0} counters via the
 * media driver; the co-located clustertools sidecar exposes them on {@code /prometheus} as
 * {@code aeron_cache_subscriptions_total} / {@code aeron_cache_subscriptions_active}, parsed by
 * {@code AeronCountersPrometheusFormatter}.
 *
 * <p>Subscription traffic is driven over HTTP through the near cache: priming a cache opens a whole-cache
 * cluster subscription, a write to the warm cache publishes an update to that subscriber, and stopping it
 * unsubscribes. This proves the subscribe / update-published / unsubscribe families and the active-count
 * gauge against a live driver, which the formatter's own unit test (synthetic labels only) cannot.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClusterSubscriptionCountersTest {

    private static final String SUBS_TOTAL = "aeron_cache_subscriptions_total";
    private static final String SUBS_ACTIVE = "aeron_cache_subscriptions_active";
    private static final String CACHE_ID = "subscription-metrics-cache";
    private static final int ITEM_COUNT = 3;

    private LiveMetricsCluster cluster;

    @BeforeAll
    void startCluster() throws Exception {
        cluster = ClusterToolsMetricsHarness.start(true);
    }

    @AfterAll
    void stopCluster() {
        if (cluster != null) {
            cluster.close();
        }
    }

    @Test
    @DisplayName("Near warm/update/stop advance aeron_cache_subscriptions_total on the node's driver counters")
    void subscriptionCountersAdvanceOnNearCacheLifecycle() {
        // Arrange: a seeded source cache on the cluster, and the current subscription-event counters.
        var http = cluster.http();
        http.createCache(CACHE_ID);
        for (int i = 0; i < ITEM_COUNT; i++) {
            http.putItem(CACHE_ID, "Key" + i, "Value" + i);
        }
        double subscribesBefore = subscriptions("WholeCacheSubscribe");

        // Act: prime the near cache, opening a whole-cache subscription on the cluster.
        http.primeNearCache(CACHE_ID);

        // Assert: the cluster recorded a whole-cache subscribe and reports at least one active subscription
        // while the near copy is warm. A >= delta keeps us robust to any internal subscription traffic.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> {
            MatcherAssert.assertThat(subscriptions("WholeCacheSubscribe"),
                    Matchers.greaterThanOrEqualTo(subscribesBefore + 1));
            MatcherAssert.assertThat(activeSubscriptions(), Matchers.greaterThanOrEqualTo(1.0));
        });

        // Act: write a new item to the now-warm cache, which the cluster publishes to the live subscriber.
        double updatesBefore = subscriptions("UpdatePublished");
        http.putItem(CACHE_ID, "KeyLive", "ValueLive");

        // Assert: the cluster recorded at least one update published to a subscribed session.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                MatcherAssert.assertThat(subscriptions("UpdatePublished"),
                        Matchers.greaterThanOrEqualTo(updatesBefore + 1)));

        // Act: stop near caching, dropping the subscription.
        double unsubscribesBefore = subscriptions("Unsubscribe");
        http.stopNearCache(CACHE_ID);

        // Assert: the cluster recorded the unsubscribe.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() ->
                MatcherAssert.assertThat(subscriptions("Unsubscribe"),
                        Matchers.greaterThanOrEqualTo(unsubscribesBefore + 1)));
    }

    private double subscriptions(String event) {
        return PrometheusMetrics.sampleValue(cluster.prometheusBaseUri(), cluster.prometheusPort(),
                SUBS_TOTAL, Map.of("subscription", "cache", "event", event));
    }

    private double activeSubscriptions() {
        return PrometheusMetrics.sampleValue(cluster.prometheusBaseUri(), cluster.prometheusPort(),
                SUBS_ACTIVE, Map.of("subscription", "cache"));
    }
}
