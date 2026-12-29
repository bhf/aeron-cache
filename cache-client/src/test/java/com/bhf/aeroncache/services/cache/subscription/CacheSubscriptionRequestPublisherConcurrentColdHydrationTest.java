package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the guard against the concurrent cold-hydration race on the shared subscription publisher: when two
 * whole-cache FULL subscribers hydrate the same cold cache at once, only the first (the primer) requests a
 * cluster snapshot - a second snapshot subscribe would come back DUPLICATE_SUBSCRIPTION with no entries - and
 * the second subscriber defers, riding the shared subscription and being hydrated from the local copy once the
 * primer's snapshot lands (its end-of-batch). A subscriber that arrives after the prime has completed rides the
 * ready local copy directly.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CacheSubscriptionRequestPublisher - concurrent cold hydration guard")
class CacheSubscriptionRequestPublisherConcurrentColdHydrationTest {

    private static final String NEAR_SESSION = "near-cache";
    private static final String CACHE = "cache-1";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    NearCacheManager<Object> nearCacheManager;

    @Mock
    AeronCache cluster;

    @SuppressWarnings({"unchecked", "rawtypes"})
    private CacheSubscriptionRequestPublisher newPublisher() {
        return new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager, NEAR_SESSION);
    }

    /** Stub the near cache's local copy of {@link #CACHE} so a replay from it produces the given entries. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void givenLocalCopy(Map<String, Object> entries) {
        NearCache nearCache = org.mockito.Mockito.mock(NearCache.class);
        lenient().when(nearCache.snapshot()).thenReturn((Map) entries);
        lenient().doCallRealMethod().when(nearCache).forEachHeld(org.mockito.ArgumentMatchers.any());
        lenient().when(nearCacheManager.get(CACHE)).thenReturn(nearCache);
    }

    /** A successful end-of-batch subscribe result for the given request, carrying no inline entries. */
    private CacheSubscriptionResult<?, ?, ?> successEob(String requestId) {
        var result = org.mockito.Mockito.mock(CacheSubscriptionResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.getStatus()).thenReturn(CacheOperationStatus.SUCCESS);
        when(result.isEob()).thenReturn(true);
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A second cold whole-cache subscriber defers and is hydrated from the local copy on the primer's EOB")
    void concurrentColdSubscriberDefersAndHydratesOnPrimeEob() {
        // Arrange
        var sut = newPublisher();
        var localCopy = new LinkedHashMap<String, Object>();
        localCopy.put("k1", "v1");
        localCopy.put("k2", "v2");
        givenLocalCopy(localCopy);

        List<CacheUpdateEvent<Object>> primerEvents = new ArrayList<>();
        List<CacheUpdateEvent<Object>> deferredEvents = new ArrayList<>();
        // Snapshot the flyweight's fields on receipt, as a real subscriber does, so collected entries are stable.
        Consumer<StreamingUpdate> primerConsumer = u -> primerEvents.add(u.toEvent());
        Consumer<StreamingUpdate> deferredConsumer = u -> deferredEvents.add(u.toEvent());
        var primerAcked = new AtomicBoolean(false);
        var deferredAcked = new AtomicBoolean(false);

        // Act - the primer subscribes to the cold cache, then a second subscriber arrives while it is still
        // priming (no cluster result has been delivered yet).
        sut.subscribeToCache(cluster, v -> { }, () -> primerAcked.set(true), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-primer", "req-primer", true, primerConsumer);
        sut.subscribeToCache(cluster, v -> { }, () -> deferredAcked.set(true), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-deferred", "req-deferred", true, deferredConsumer);

        // Assert - only the primer has subscribed to the cluster; the deferred subscriber has not issued a
        // second (would-be duplicate) snapshot subscribe, but is acked immediately as it rides the shared one.
        verify(rbPublisher, times(1)).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), anyBoolean());
        assertTrue(deferredAcked.get(), "a deferred subscriber is acked as soon as it rides the shared subscription");
        assertFalse(primerAcked.get(), "the primer is acked on its cluster subscribe confirmation, not before");
        assertTrue(deferredEvents.isEmpty(), "the deferred subscriber is not hydrated until the prime completes");

        // Act - the primer's snapshot lands and completes (end-of-batch).
        sut.handleCacheSubscribeResponse((CacheSubscriptionResult) successEob("req-primer"));

        // Assert - the primer is now acked, and the deferred subscriber has been hydrated from the local copy,
        // in snapshot order, stamped with its own request id, without any further cluster subscribe.
        assertTrue(primerAcked.get(), "the primer is acked once its snapshot subscribe confirms");
        verify(rbPublisher, times(1)).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), anyBoolean());
        assertEquals(2, deferredEvents.size(), "the deferred subscriber is hydrated with the whole local copy");
        assertEquals(CacheUpdateEvent.EventType.ADD_ITEM, deferredEvents.get(0).eventType());
        assertEquals("k1", deferredEvents.get(0).itemKey());
        assertEquals("v1", deferredEvents.get(0).itemValue());
        assertEquals("k2", deferredEvents.get(1).itemKey());
        assertEquals("req-deferred", deferredEvents.get(0).requestId(), "replayed events carry the subscriber's request id");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A single cold whole-cache subscriber primes the cache with exactly one snapshot subscribe")
    void singleColdSubscriberPrimesWithOneSnapshot() {
        // Arrange
        var sut = newPublisher();

        // Act
        sut.subscribeToCache(cluster, v -> { }, () -> { }, List.of(CACHE), null, SubscriptionMode.FULL,
                "client-primer", "req-primer", true, e -> { });

        // Assert - one snapshot subscribe to the cluster (sendSnapshot == true); the internal near cache session
        // rides it rather than issuing its own.
        verify(rbPublisher, times(1)).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), org.mockito.ArgumentMatchers.eq(true));
        verify(rbPublisher, never()).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), org.mockito.ArgumentMatchers.eq(false));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A subscriber arriving after the prime completes rides the ready local copy without a cluster subscribe")
    void subscriberAfterPrimeRidesReadyCopy() {
        // Arrange - prime the cache and complete its snapshot.
        var sut = newPublisher();
        var localCopy = new LinkedHashMap<String, Object>();
        localCopy.put("k1", "v1");
        givenLocalCopy(localCopy);
        sut.subscribeToCache(cluster, v -> { }, () -> { }, List.of(CACHE), null, SubscriptionMode.FULL,
                "client-primer", "req-primer", true, e -> { });
        sut.handleCacheSubscribeResponse((CacheSubscriptionResult) successEob("req-primer"));

        List<CacheUpdateEvent<Object>> lateEvents = new ArrayList<>();
        Consumer<StreamingUpdate> lateConsumer = u -> lateEvents.add(u.toEvent());
        var lateAcked = new AtomicBoolean(false);

        // Act - a later subscriber on the now-ready cache.
        sut.subscribeToCache(cluster, v -> { }, () -> lateAcked.set(true), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-late", "req-late", true, lateConsumer);

        // Assert - no additional cluster subscribe (still just the primer's one), hydrated from the local copy,
        // and acked immediately.
        verify(rbPublisher, times(1)).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), anyBoolean());
        assertTrue(lateAcked.get(), "riding a ready local copy acks immediately");
        assertEquals(1, lateEvents.size(), "the late subscriber is hydrated from the ready local copy");
        assertEquals("k1", lateEvents.get(0).itemKey());
    }
}
