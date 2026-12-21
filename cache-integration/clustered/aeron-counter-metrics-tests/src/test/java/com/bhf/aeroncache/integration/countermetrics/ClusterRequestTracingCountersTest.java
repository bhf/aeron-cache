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
 * End-to-end coverage for the cache request-tracing counters (Aeron counter type 2000). A single clustered
 * node registers an {@code AeronCache-Requests-&lt;Operation&gt;-node0} counter per cache operation via its
 * media-driver tracing service; the co-located clustertools sidecar reads that driver and exposes the
 * counters on {@code /prometheus} as {@code aeron_cache_requests_total}, parsed by
 * {@code AeronCountersPrometheusFormatter}.
 *
 * <p>This proves the whole path against a live driver - the formatter's own unit test only ever sees
 * synthetic counter labels. Cache adds and gets driven over the HTTP interface must advance the
 * {@code AddCacheEntry} and {@code GetCacheEntry} families.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClusterRequestTracingCountersTest {

    private static final String REQUESTS_TOTAL = "aeron_cache_requests_total";
    private static final String CACHE_ID = "tracing-metrics-cache";
    private static final int ADD_COUNT = 5;
    private static final int GET_COUNT = 3;

    private LiveMetricsCluster cluster;

    @BeforeAll
    void startCluster() throws Exception {
        cluster = ClusterToolsMetricsHarness.start();
    }

    @AfterAll
    void stopCluster() {
        if (cluster != null) {
            cluster.close();
        }
    }

    @Test
    @DisplayName("Cache add/get operations advance aeron_cache_requests_total on the node's driver counters")
    void requestTracingCountersAdvanceOnCacheOperations() {
        // Arrange: baseline the node's request-tracing counters as exposed by the clustertools /prometheus,
        // so we can assert on the delta rather than an absolute other traffic may have moved.
        var http = cluster.http();
        double addsBefore = requests("AddCacheEntry");
        double getsBefore = requests("GetCacheEntry");

        // Act: drive a known number of adds and gets through the HTTP interface. Each runs through the
        // cluster's command handlers, which record the operation on the Aeron-counter tracing service.
        http.createCache(CACHE_ID);
        for (int i = 0; i < ADD_COUNT; i++) {
            http.putItem(CACHE_ID, "Key" + i, "Value" + i);
        }
        for (int i = 0; i < GET_COUNT; i++) {
            http.getItemValue(CACHE_ID, "Key0");
        }

        // Assert: both families advanced by at least the number of operations driven. A >= delta keeps us
        // robust to any internal traffic on the same node; polling absorbs the counters-file read lag.
        Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> {
            MatcherAssert.assertThat(requests("AddCacheEntry"),
                    Matchers.greaterThanOrEqualTo(addsBefore + ADD_COUNT));
            MatcherAssert.assertThat(requests("GetCacheEntry"),
                    Matchers.greaterThanOrEqualTo(getsBefore + GET_COUNT));
        });
    }

    private double requests(String operation) {
        return PrometheusMetrics.sampleValue(cluster.prometheusBaseUri(), cluster.prometheusPort(),
                REQUESTS_TOTAL, Map.of("operation", operation));
    }
}
