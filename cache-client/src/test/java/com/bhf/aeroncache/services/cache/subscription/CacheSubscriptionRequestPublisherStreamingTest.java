package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.types.ReusableString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Covers {@link CacheSubscriptionRequestPublisher}'s streaming fan-out: once a client session is subscribed, each
 * cluster response handler ({@code handleCacheCleared}, {@code handleCacheEntryUpdated}, the counter handlers, ...)
 * must turn the result into the right {@link CacheUpdateEvent} and dispatch it to the session's consumer, honouring
 * per-subscriber key filters. Also covers the subscription stat gauges and explicit unsubscribe. The near cache is
 * left disabled so the plain subscribe/dispatch path is exercised directly.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class CacheSubscriptionRequestPublisherStreamingTest {

    private static final String CACHE = "cache-1";
    private static final String SESSION = "client-1";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    AeronCache cluster;

    CacheSubscriptionRequestPublisher sut;

    final List<CacheUpdateEvent> events = new ArrayList<>();
    // Snapshot the fan-out flyweight's fields on receipt (as a real subscriber encodes immediately), since the
    // publisher reuses one StreamingUpdate instance across a mutation's subscribers and across mutations.
    final Consumer<StreamingUpdate> consumer = u -> events.add(u.toEvent());
    final Consumer<Void> failureHandler = v -> { };

    @BeforeEach
    void setup() {
        sut = new CacheSubscriptionRequestPublisher(rbPublisher);
    }

    private void subscribeWholeCache(String sessionId) {
        sut.subscribeToCache(cluster, failureHandler, () -> { }, List.of(CACHE), null, SubscriptionMode.FULL,
                sessionId, "req-sub", false, consumer);
    }

    private void subscribeKeyed(String sessionId, String key) {
        sut.subscribeToCache(cluster, failureHandler, () -> { }, List.of(CACHE), List.of(key), SubscriptionMode.FULL,
                sessionId, "req-sub", false, consumer);
    }

    private static CacheEntryUpdateResult update(String cacheId, String key, String value, boolean patch) {
        var result = new CacheEntryUpdateResult<>(ReusableString.build(cacheId), ReusableString.build(key),
                ReusableString.build(value));
        result.setRequestId("req-upd");
        result.setPatch(patch);
        return result;
    }

    @Test
    @HappyPath
    @DisplayName("A full entry update is dispatched to the subscriber as an ADD_ITEM event")
    void shouldDispatchFullUpdateAsAddItem() {
        // Arrange
        subscribeWholeCache(SESSION);

        // Act
        sut.handleCacheEntryUpdated(update(CACHE, "key-1", "val-1", false));

        // Assert
        assertEquals(1, events.size());
        var event = events.get(0);
        assertEquals(CacheUpdateEvent.EventType.ADD_ITEM, event.eventType());
        assertEquals("key-1", event.itemKey());
        assertEquals("val-1", event.itemValue());
    }

    @Test
    @DisplayName("A cluster-patch entry update is dispatched as a PATCH_ITEM event")
    void shouldDispatchClusterPatchAsPatchItem() {
        // Arrange
        subscribeWholeCache(SESSION);

        // Act
        sut.handleCacheEntryUpdated(update(CACHE, "key-1", "{\"a\":1}", true));

        // Assert
        assertEquals(CacheUpdateEvent.EventType.PATCH_ITEM, events.get(0).eventType());
    }

    @Test
    @DisplayName("A cache cleared result is dispatched as a CLEAR_CACHE event")
    void shouldDispatchCacheCleared() {
        // Arrange
        subscribeWholeCache(SESSION);
        var result = new ClearCacheResult<>(ReusableString.build(CACHE));
        result.setRequestId("req-clear");
        result.setStatus(CacheOperationStatus.SUCCESS);

        // Act
        sut.handleCacheCleared(result);

        // Assert
        assertEquals(CacheUpdateEvent.EventType.CLEAR_CACHE, events.get(0).eventType());
    }

    @Test
    @DisplayName("A cache deleted result is dispatched as a DELETE_CACHE event")
    void shouldDispatchCacheDeleted() {
        // Arrange
        subscribeWholeCache(SESSION);
        var result = new DeleteCacheResult<>(ReusableString.build(CACHE));
        result.setRequestId("req-del");
        result.setStatus(CacheOperationStatus.SUCCESS);

        // Act
        sut.handleCacheDeleted(result);

        // Assert
        assertEquals(CacheUpdateEvent.EventType.DELETE_CACHE, events.get(0).eventType());
    }

    @Test
    @DisplayName("An entry removed result is dispatched as a REMOVE_ITEM event")
    void shouldDispatchEntryRemoved() {
        // Arrange
        subscribeWholeCache(SESSION);
        var result = new RemoveCacheEntryResult<>(ReusableString.build(CACHE), ReusableString.build("key-1"));
        result.setRequestId("req-rm");
        result.setStatus(CacheOperationStatus.SUCCESS);

        // Act
        sut.handleCacheEntryRemoved(result);

        // Assert
        var event = events.get(0);
        assertEquals(CacheUpdateEvent.EventType.REMOVE_ITEM, event.eventType());
        assertEquals("key-1", event.itemKey());
    }

    @Test
    @DisplayName("Failed remove, clear and delete results reach the near cache but not client subscribers")
    void shouldDispatchFailedResultsToNearCacheOnly() {
        // Arrange - a hydrating subscriber warms the cache, which registers the near cache's own session.
        NearCacheManager<Object> nearCacheManager = mock(NearCacheManager.class);
        sut = new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager, "near-session");
        sut.subscribeToCache(cluster, failureHandler, () -> { }, List.of(CACHE), null, SubscriptionMode.FULL,
                SESSION, "req-sub", true, consumer);
        var remove = new RemoveCacheEntryResult<>(ReusableString.build(CACHE), ReusableString.build("key-1"));
        remove.setRequestId("r1");
        remove.setStatus(CacheOperationStatus.UNKNOWN_KEY);
        var clear = new ClearCacheResult<>(ReusableString.build(CACHE));
        clear.setRequestId("r2");
        clear.setStatus(CacheOperationStatus.UNKNOWN_CACHE);
        var delete = new DeleteCacheResult<>(ReusableString.build(CACHE));
        delete.setRequestId("r3");
        delete.setStatus(CacheOperationStatus.UNKNOWN_CACHE);

        // Act
        sut.handleCacheEntryRemoved(remove);
        sut.handleCacheCleared(clear);
        sut.handleCacheDeleted(delete);

        // Assert
        assertTrue(events.isEmpty());
        verify(nearCacheManager).handleCacheUpdate(CACHE, CacheUpdateEvent.EventType.REMOVE_ITEM, "key-1", null);
        verify(nearCacheManager).handleCacheUpdate(CACHE, CacheUpdateEvent.EventType.CLEAR_CACHE, null, null);
        verify(nearCacheManager).handleCacheUpdate(CACHE, CacheUpdateEvent.EventType.DELETE_CACHE, null, null);
    }

    @Test
    @DisplayName("A keyed subscriber only receives events for keys it subscribed to")
    void shouldFilterEventsByKeyForKeyedSubscriber() {
        // Arrange
        subscribeKeyed(SESSION, "key-1");

        // Act - an update to an unsubscribed key is filtered out, the subscribed key is delivered
        sut.handleCacheEntryUpdated(update(CACHE, "key-2", "other", false));
        sut.handleCacheEntryUpdated(update(CACHE, "key-1", "mine", false));

        // Assert
        assertEquals(1, events.size());
        assertEquals("key-1", events.get(0).itemKey());
    }

    @Test
    @DisplayName("Counter increment, decrement and set results are each dispatched as ADD_ITEM with the value")
    void shouldDispatchCounterValues() {
        // Arrange
        subscribeWholeCache(SESSION);

        var inc = new IncrementCounterResult<>(ReusableString.build(CACHE), ReusableString.build("c"));
        inc.setRequestId("r1");
        inc.setCounterValue(5L);
        inc.setStatus(CacheOperationStatus.SUCCESS);
        var dec = new DecrementCounterResult<>(ReusableString.build(CACHE), ReusableString.build("c"));
        dec.setRequestId("r2");
        dec.setCounterValue(3L);
        dec.setStatus(CacheOperationStatus.SUCCESS);
        var set = new SetCounterResult<>(ReusableString.build(CACHE), ReusableString.build("c"));
        set.setRequestId("r3");
        set.setCounterValue(9L);
        set.setStatus(CacheOperationStatus.SUCCESS);

        // Act
        sut.handleCounterIncremented(inc);
        sut.handleCounterDecremented(dec);
        sut.handleCounterSet(set);

        // Assert
        assertEquals(3, events.size());
        assertTrue(events.stream().allMatch(e -> e.eventType() == CacheUpdateEvent.EventType.ADD_ITEM));
        assertEquals(List.of(5L, 3L, 9L), events.stream().map(CacheUpdateEvent::itemValue).toList());
    }

    @Test
    @DisplayName("Failed counter increment, decrement and set results are not dispatched to subscribers")
    void shouldNotDispatchFailedCounterResults() {
        // Arrange
        subscribeWholeCache(SESSION);
        var inc = new IncrementCounterResult<>(ReusableString.build(CACHE), ReusableString.build("unknown"));
        inc.setRequestId("r1");
        inc.setStatus(CacheOperationStatus.UNKNOWN_KEY);
        var dec = new DecrementCounterResult<>(ReusableString.build(CACHE), ReusableString.build("unknown"));
        dec.setRequestId("r2");
        dec.setStatus(CacheOperationStatus.UNKNOWN_KEY);
        var set = new SetCounterResult<>(ReusableString.build(CACHE), ReusableString.build("unknown"));
        set.setRequestId("r3");
        set.setStatus(CacheOperationStatus.UNKNOWN_KEY);

        // Act
        sut.handleCounterIncremented(inc);
        sut.handleCounterDecremented(dec);
        sut.handleCounterSet(set);

        // Assert
        assertTrue(events.isEmpty());
    }

    @Test
    @DisplayName("No subscribers for a cache means an update is dropped silently")
    void shouldDropUpdateWithNoSubscribers() {
        // Act - nothing subscribed to CACHE
        sut.handleCacheEntryUpdated(update(CACHE, "key-1", "val", false));

        // Assert
        assertTrue(events.isEmpty());
    }

    @Test
    @DisplayName("Subscription stat gauges reflect the registered client sessions")
    void shouldReportSubscriptionStats() {
        // Arrange / Act
        subscribeWholeCache(SESSION);
        subscribeKeyed("client-2", "key-1");

        // Assert
        assertEquals(1d, sut.subscriptionCount(false), "one whole-cache subscription");
        assertEquals(1d, sut.subscriptionCount(true), "one keyed subscription");
        assertEquals(2d, sut.subscriberSessionCount(), "two distinct client sessions");
    }

    @Test
    @DisplayName("Explicit unsubscribe of the last subscriber sends a cluster unsubscribe")
    void shouldSendClusterUnsubscribeForLastSubscriber() {
        // Arrange
        subscribeWholeCache(SESSION);

        // Act
        sut.unsubscribeSession(cluster, "req-unsub", SESSION, CACHE);

        // Assert
        verify(rbPublisher).sendCacheUnsubscribe(anyString(), eq(CACHE));
        assertEquals(0d, sut.subscriberSessionCount(), "no sessions remain after the last unsubscribe");
    }

    @Test
    @DisplayName("Non-concurrent (queued-agent) publisher removes a multi-cache session and resets its gauges")
    void shouldRemoveMultiCacheSessionOnNonConcurrentPublisher() {
        // Arrange - a non-concurrent publisher backs its subscription maps with plain HashMaps, as the single
        // queued agent thread owns every mutation. Removing a whole session drops each cache's last subscriber,
        // which structurally modifies the map while removeSession iterates it - safe only via the key snapshot.
        var nonConcurrent = new CacheSubscriptionRequestPublisher(rbPublisher, null, null, false);
        nonConcurrent.subscribeToCache(cluster, failureHandler, () -> { }, List.of("cache-a", "cache-b"), null,
                SubscriptionMode.FULL, SESSION, "req-sub", false, consumer);
        assertEquals(2d, nonConcurrent.subscriptionCount(false), "two whole-cache subscriptions registered");

        // Act
        nonConcurrent.removeSession(cluster, "req-close", SESSION);

        // Assert
        assertEquals(0d, nonConcurrent.subscriberSessionCount(), "no sessions remain after session removal");
        assertEquals(0d, nonConcurrent.subscriptionCount(false), "no subscriptions remain after session removal");
    }
}
