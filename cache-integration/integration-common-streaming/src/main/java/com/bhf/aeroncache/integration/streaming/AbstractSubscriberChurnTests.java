package com.bhf.aeroncache.integration.streaming;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.CacheTestEndpoints;
import com.bhf.aeroncache.integration.config.TestEndpointsProvider;
import com.bhf.aeroncache.integration.metrics.PrometheusMetrics;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import org.awaitility.Awaitility;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Checks that a web gateway drops a client's subscriptions when the client disconnects, so subscriber churn does
 * not leak, and that doing so does not disturb subscribers on the other web gateway.
 *
 * <p>No updates are published to the churned caches: a gateway must notice the disconnect by itself rather than
 * when it next fails to deliver an update.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(BackendTestLauncher.class)
public abstract class AbstractSubscriberChurnTests {

    private static final String SUBSCRIBERS_ACTIVE = "aeroncache_subscribers_active";
    private static final int MIN_CHURNED_SUBSCRIBERS = 10;
    private static final long AWAIT_SECONDS = 60;

    private final TestEndpointsProvider httpEndpoints = new CacheTestEndpoints();
    private final StreamingHelper otherGateway;

    /**
     * @param otherGateway a streaming client for the other web gateway (SSE when testing WS, and vice versa).
     */
    protected AbstractSubscriberChurnTests(StreamingHelper otherGateway) {
        this.otherGateway = otherGateway;
    }

    /**
     * Connect one client subscribed to all the given caches, returning once its subscriptions are confirmed.
     *
     * @return a handle that disconnects the client.
     */
    protected abstract Runnable connectSubscriber(BackendTestResource backend, List<String> cacheIds);

    /** The base URI ({@code http://host}) of the metrics endpoint of the gateway under test. */
    protected abstract String metricsBaseUri(BackendTestResource backend);

    /** The port of the metrics endpoint of the gateway under test. */
    protected abstract int metricsPort(BackendTestResource backend);

    @Test
    @DisplayName("Should drop single-cache subscribers when they disconnect from an idle cache")
    @HappyPath
    void shouldDropSingleCacheSubscribers(BackendTestResource backend) {
        shouldDropSubscribers(backend, List.of(cacheId("Single")));
    }

    @Test
    @DisplayName("Should drop multi-cache subscribers when they disconnect from idle caches")
    @HappyPath
    void shouldDropMultiCacheSubscribers(BackendTestResource backend) {
        shouldDropSubscribers(backend, List.of(cacheId("MultiA"), cacheId("MultiB")));
    }

    @Test
    @DisplayName("Should keep streaming to the other gateway when the last subscriber on this gateway disconnects")
    @HappyPath
    void shouldNotDisturbOtherGateway(BackendTestResource backend) {
        // Arrange: the same cache subscribed to through both gateways.
        var cacheId = cacheId("Shared");
        CacheTestUtils.createCache(cacheId, backend, httpEndpoints);
        var otherReady = new CompletableFuture<Void>();
        var otherEvents = otherGateway.getEvents(backend, cacheId, 1, otherReady);
        Awaitility.await().atMost(AWAIT_SECONDS, TimeUnit.SECONDS).until(otherReady::isDone);
        var before = activeSubscribers(backend);
        var disconnect = connectSubscriber(backend, List.of(cacheId));

        // Act: the only subscriber on this gateway leaves, then the cache is updated.
        disconnect.run();
        awaitActiveSubscribersAtMost(backend, before);
        CacheTestUtils.addItem(cacheId, "Key", "Value", backend, httpEndpoints);

        // Assert: the other gateway still receives the update.
        Awaitility.await().atMost(AWAIT_SECONDS, TimeUnit.SECONDS).until(otherEvents::isDone);
        var event = otherEvents.join().getFirst();
        MatcherAssert.assertThat(event.eventType(), Matchers.is(CacheUpdateEvent.EventType.ADD_ITEM));
        MatcherAssert.assertThat(event.itemKey(), Matchers.is("Key"));
        MatcherAssert.assertThat(event.itemValue(), Matchers.is("Value"));
    }

    private void shouldDropSubscribers(BackendTestResource backend, List<String> cacheIds) {
        // Arrange: clients left behind by other test classes may drop off while this runs, so churn more
        // subscribers than are already there - then their departure cannot hide a leak of the churned ones.
        cacheIds.forEach(cacheId -> CacheTestUtils.createCache(cacheId, backend, httpEndpoints));
        var before = activeSubscribers(backend);
        var churned = before + MIN_CHURNED_SUBSCRIBERS;
        var disconnects = new ArrayList<Runnable>();
        for (int i = 0; i < churned; i++) {
            disconnects.add(connectSubscriber(backend, cacheIds));
        }
        MatcherAssert.assertThat(activeSubscribers(backend), Matchers.greaterThanOrEqualTo(churned));

        // Act
        disconnects.forEach(Runnable::run);

        // Assert
        awaitActiveSubscribersAtMost(backend, before);
    }

    private void awaitActiveSubscribersAtMost(BackendTestResource backend, int expected) {
        Awaitility.await().atMost(AWAIT_SECONDS, TimeUnit.SECONDS).untilAsserted(() ->
                MatcherAssert.assertThat(activeSubscribers(backend), Matchers.lessThanOrEqualTo(expected)));
    }

    private int activeSubscribers(BackendTestResource backend) {
        return (int) PrometheusMetrics.sampleValue(metricsBaseUri(backend), metricsPort(backend),
                SUBSCRIBERS_ACTIVE, Map.of("domain", "cache"));
    }

    private String cacheId(String suffix) {
        return getClass().getSimpleName() + suffix;
    }
}
