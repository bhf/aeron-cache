package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.inOrder;

/** The subscription gauges, which are adjusted on each change rather than recounted. */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class GatewaySubscriptionPublisherCountsTest {

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    GatewayMetrics metrics;

    @Mock
    AeronCache cluster;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should publish counts as sessions subscribe, unsubscribe and close")
    void shouldPublishCounts(boolean concurrent) {
        // Arrange
        var sut = new GatewaySubscriptionPublisher(rbPublisher, null, null, concurrent);
        sut.setMetrics(metrics, "cache");

        // Act
        subscribe(sut, "s1", List.of("a", "b"), null);
        subscribe(sut, "s2", List.of("a"), List.of("k"));
        sut.unsubscribeSession(cluster, "r", "s1", "a");
        sut.handleClosed(cluster, "r", "s1");
        sut.handleClosed(cluster, "r", "s2");

        // Assert
        InOrder order = inOrder(metrics);
        order.verify(metrics).setSubscriptions("cache", 0, 0, 0);
        order.verify(metrics).setSubscriptions("cache", 2, 0, 1);
        order.verify(metrics).setSubscriptions("cache", 2, 1, 2);
        order.verify(metrics).setSubscriptions("cache", 1, 1, 2);
        order.verify(metrics).setSubscriptions("cache", 0, 1, 1);
        order.verify(metrics).setSubscriptions("cache", 0, 0, 0);
    }

    private void subscribe(GatewaySubscriptionPublisher sut, String session, List<String> caches, List<String> keys) {
        var sink = new GatewaySessionSink(update -> { }, () -> { }, failure -> { });
        sut.subscribeToCache(cluster, sink, sink, caches, keys, SubscriptionMode.FULL, session, "r", false);
    }
}
