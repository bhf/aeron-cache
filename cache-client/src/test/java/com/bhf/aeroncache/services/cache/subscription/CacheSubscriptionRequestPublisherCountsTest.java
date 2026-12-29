package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The subscription gauges, which are adjusted on each change rather than recounted. */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class CacheSubscriptionRequestPublisherCountsTest {

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    NearCacheManager<Object> nearCacheManager;

    @Mock
    AeronCache cluster;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should count subscriptions per cache and sessions once")
    void shouldCountSubscriptionsAndSessions(boolean concurrent) {
        // Arrange
        var sut = new CacheSubscriptionRequestPublisher(rbPublisher, null, null, concurrent);

        // Act
        subscribe(sut, "s1", List.of("a", "b"), null);
        subscribe(sut, "s1", List.of("c"), List.of("k"));
        subscribe(sut, "s2", List.of("a"), null);

        // Assert
        assertCounts(sut, 3, 1, 2, 2, 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should return to zero after sessions churn")
    void shouldReturnToZeroAfterChurn(boolean concurrent) {
        // Arrange
        var sut = new CacheSubscriptionRequestPublisher(rbPublisher, null, null, concurrent);
        subscribe(sut, "stays", List.of("a"), null);

        // Act
        for (int i = 0; i < 500; i++) {
            subscribe(sut, "s" + i, List.of("a", "b"), i % 2 == 0 ? null : Arrays.asList("k", null));
            if (i % 3 == 0) {
                sut.unsubscribeSession(cluster, "r", "s" + i, "a");
            }
            sut.removeSession(cluster, "r", "s" + i);
            sut.removeSession(cluster, "r", "s" + i);
        }

        // Assert
        assertCounts(sut, 1, 0, 1, 1, 0);
        sut.removeSession(cluster, "r", "stays");
        assertCounts(sut, 0, 0, 0, 0, 0);
    }

    @Test
    @DisplayName("Should not count the near cache's own session")
    void shouldNotCountNearCacheSession() {
        // Arrange
        var sut = new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager, "near", false);

        // Act
        sut.nearCache().primeNearCache(cluster, "a");
        subscribe(sut, "s1", List.of("a"), null);

        // Assert
        assertCounts(sut, 1, 0, 1, 1, 0);
        sut.removeSession(cluster, "r", "s1");
        assertCounts(sut, 0, 0, 0, 0, 0);
    }

    private void subscribe(CacheSubscriptionRequestPublisher sut, String session, List<String> caches, List<String> keys) {
        sut.subscribeToCache(cluster, v -> { }, () -> { }, caches, keys, SubscriptionMode.FULL, session, "r", false,
                update -> { });
    }

    private static void assertCounts(CacheSubscriptionRequestPublisher sut, int whole, int keyed, int sessions,
                                     int wholeSessions, int keyedSessions) {
        assertEquals(whole, sut.subscriptionCount(false), "whole-cache subscriptions");
        assertEquals(keyed, sut.subscriptionCount(true), "keyed subscriptions");
        assertEquals(sessions, sut.subscriberSessionCount(), "sessions");
        assertEquals(wholeSessions, sut.nearSubscriberCount(false), "whole-cache sessions");
        assertEquals(keyedSessions, sut.nearSubscriberCount(true), "keyed sessions");
    }
}
