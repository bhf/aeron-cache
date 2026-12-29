package com.bhf.aeroncache.services.subscription;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.services.subscription.metrics.SubscriptionServiceMetrics;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.cluster.service.ClientSession;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CacheSubscriptionServiceImplTest {

    private static final int MSG_LEN = 10;

    private CacheSubscriptionServiceImpl<ReusableString, ReusableString, ReusableString> sut;
    private CacheSubscriptionResult<ReusableString, ReusableString, ReusableString> subscriptionResult;
    private CacheUnsubscribeResult<ReusableString> unsubscribeResult;
    private final MutableDirectBuffer egressBuffer = new UnsafeBuffer(new byte[128]);

    @Mock
    private IdleStrategy idleStrategy;

    @Mock
    private SubscriptionServiceMetrics metrics;

    @Mock
    private ClientSession sessionA;

    @Mock
    private ClientSession sessionB;

    @BeforeEach
    void setUp() {
        subscriptionResult = new CacheSubscriptionResult<>(new ReusableString());
        unsubscribeResult = new CacheUnsubscribeResult<>(new ReusableString());
        sut = new CacheSubscriptionServiceImpl<>(idleStrategy, subscriptionResult, unsubscribeResult,
                ReusableString::new, ReusableString::new, metrics);
    }

    @Test
    @HappyPath
    @DisplayName("Should record a new whole-cache subscription, report success and update metrics")
    void shouldSubscribeToWholeCache() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");

        // Act
        CacheSubscriptionResult<ReusableString, ReusableString, ReusableString> result =
                sut.subscribe(sessionA, cacheId, requestId("req-1"));

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals("req-1", result.getRequestId());
        assertEquals("cache-1", result.getCacheId().toString());
        verify(metrics).onWholeCacheSubscription();
        verify(metrics).setActiveSubscriptions(1L);
    }

    @Test
    @DisplayName("Should report a duplicate whole-cache subscription when the same session subscribes twice")
    void shouldReportDuplicateWholeCacheSubscription() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        sut.subscribe(sessionA, cacheId, requestId("req-1"));

        // Act
        CacheSubscriptionResult<ReusableString, ReusableString, ReusableString> result =
                sut.subscribe(sessionA, cacheId, requestId("req-2"));

        // Assert
        assertEquals(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, result.getStatus());
        verify(metrics).onDuplicateSubscription();
        verify(metrics, times(1)).onWholeCacheSubscription();
        verify(metrics, times(1)).setActiveSubscriptions(1L);
    }

    @Test
    @HappyPath
    @DisplayName("Should record a new key subscription, report success and update metrics")
    void shouldSubscribeToKey() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");

        // Act
        CacheSubscriptionResult<ReusableString, ReusableString, ReusableString> result =
                sut.subscribe(sessionA, cacheId, key, requestId("req-1"));

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals("cache-1", result.getCacheId().toString());
        verify(metrics).onKeySubscription();
        verify(metrics).setActiveSubscriptions(1L);
    }

    @Test
    @DisplayName("Should report a duplicate key subscription when the same session subscribes to a key twice")
    void shouldReportDuplicateKeySubscription() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));

        // Act
        CacheSubscriptionResult<ReusableString, ReusableString, ReusableString> result =
                sut.subscribe(sessionA, cacheId, key, requestId("req-2"));

        // Assert
        assertEquals(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, result.getStatus());
        verify(metrics).onDuplicateSubscription();
        verify(metrics, times(1)).onKeySubscription();
    }

    @Test
    @HappyPath
    @DisplayName("Should remove a whole-cache subscription on unsubscribe and update metrics")
    void shouldUnsubscribeFromWholeCache() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        when(sessionA.id()).thenReturn(1L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));

        // Act
        CacheUnsubscribeResult<ReusableString> result = sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionA);

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals("u-1", result.getRequestId());
        assertEquals("cache-1", result.getCacheId().toString());
        verify(metrics).onUnsubscription();
        verify(metrics).setActiveSubscriptions(0L);
    }

    @Test
    @DisplayName("Should remove every key subscription a session holds on a cache on unsubscribe")
    void shouldUnsubscribeFromKeys() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString keyOne = ReusableString.build("key-1");
        ReusableString keyTwo = ReusableString.build("key-2");
        sut.subscribe(sessionA, cacheId, keyOne, requestId("req-1"));
        sut.subscribe(sessionA, cacheId, keyTwo, requestId("req-2"));

        // Act
        CacheUnsubscribeResult<ReusableString> result = sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionA);

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertFalse(sut.hasSubscriber(cacheId, keyOne));
        assertFalse(sut.hasSubscriber(cacheId, keyTwo));
        verify(metrics, times(2)).onUnsubscription();
        verify(metrics).setActiveSubscriptions(0L);
    }

    @Test
    @DisplayName("Should remove both whole-cache and key subscriptions on unsubscribe")
    void shouldUnsubscribeFromWholeCacheAndKeys() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        sut.subscribe(sessionA, cacheId, key, requestId("req-2"));

        // Act
        CacheUnsubscribeResult<ReusableString> result = sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionA);

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertFalse(sut.hasSubscriber(cacheId, key));
        verify(metrics).setActiveSubscriptions(0L);
    }

    @Test
    @DisplayName("Should leave other sessions and other caches subscribed when unsubscribing from keys")
    void shouldOnlyUnsubscribeKeysForSessionAndCache() {
        // Arrange
        ReusableString cacheOne = ReusableString.build("cache-1");
        ReusableString cacheTwo = ReusableString.build("cache-2");
        ReusableString sharedKey = ReusableString.build("shared");
        ReusableString ownKey = ReusableString.build("own");
        sut.subscribe(sessionA, cacheOne, sharedKey, requestId("req-1"));
        sut.subscribe(sessionB, cacheOne, sharedKey, requestId("req-2"));
        sut.subscribe(sessionA, cacheOne, ownKey, requestId("req-3"));
        sut.subscribe(sessionA, cacheTwo, ownKey, requestId("req-4"));

        // Act
        sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionA);

        // Assert
        assertTrue(sut.hasSubscriber(cacheOne, sharedKey));
        assertFalse(sut.hasSubscriber(cacheOne, ownKey));
        assertTrue(sut.hasSubscriber(cacheTwo, ownKey));
    }

    @Test
    @DisplayName("Should accept a key subscription as new after unsubscribing")
    void shouldResubscribeToKeyAfterUnsubscribe() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));
        sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionA);

        // Act
        var result = sut.subscribe(sessionA, cacheId, key, requestId("req-2"));

        // Assert
        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertTrue(sut.hasSubscriber(cacheId, key));
    }

    @Test
    @DisplayName("Should report an unknown subscription when unsubscribing a session that never subscribed")
    void shouldReportUnknownSubscriptionOnUnsubscribe() {
        // Arrange - cache is known (sessionA subscribed) but sessionB never did.
        ReusableString cacheId = ReusableString.build("cache-1");
        sut.subscribe(sessionA, cacheId, requestId("req-1"));

        // Act
        CacheUnsubscribeResult<ReusableString> result = sut.unsubscribe(unsubscribeRequest("u-1", "cache-1"), sessionB);

        // Assert
        assertEquals(CacheOperationStatus.UNKNOWN_SUBSCRIPTION, result.getStatus());
        verify(metrics, never()).onUnsubscription();
    }

    @Test
    @DisplayName("Should report an unknown cache when unsubscribing from a cache with no subscriptions")
    void shouldReportUnknownCacheOnUnsubscribe() {
        // Act
        CacheUnsubscribeResult<ReusableString> result = sut.unsubscribe(unsubscribeRequest("u-1", "missing"), sessionA);

        // Assert
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
        verify(metrics, never()).onUnsubscription();
    }

    @Test
    @DisplayName("Should report a subscriber for a key only once a matching subscription exists")
    void shouldReportHasSubscriberForKeySubscription() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");

        // Act / Assert - no subscription yet.
        assertFalse(sut.hasSubscriber(cacheId, key));

        // Act / Assert - a key subscription makes exactly that key observed, but not others.
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));
        assertTrue(sut.hasSubscriber(cacheId, key));
        assertFalse(sut.hasSubscriber(cacheId, ReusableString.build("other-key")));
    }

    @Test
    @DisplayName("Should treat a whole-cache subscriber as a subscriber for any key in that cache")
    void shouldReportHasSubscriberForWholeCacheSubscription() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        sut.subscribe(sessionA, cacheId, requestId("req-1"));

        // Act / Assert
        assertTrue(sut.hasSubscriber(cacheId, ReusableString.build("any-key")));
    }

    @Test
    @DisplayName("Should fan an added entry out to every key subscriber")
    void shouldFanOutEntryAddedToKeySubscribers() {
        // Arrange - two sessions subscribed to the same key.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionB.id()).thenReturn(2L);
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));
        sut.subscribe(sessionB, cacheId, key, requestId("req-2"));
        AddCacheEntryResult<ReusableString, ReusableString> addResult = new AddCacheEntryResult<>(cacheId, key);

        // Act
        sut.handleEntryAdded(addResult, egressBuffer, key, ReusableString.build("value"), MSG_LEN);

        // Assert
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(sessionB).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics, times(2)).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan an added entry out to a whole-cache subscriber even with no key subscription")
    void shouldFanOutEntryAddedToWholeCacheSubscriber() {
        // Arrange - only a whole-cache subscription exists for the cache.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        AddCacheEntryResult<ReusableString, ReusableString> addResult = new AddCacheEntryResult<>(cacheId, key);

        // Act
        sut.handleEntryAdded(addResult, egressBuffer, key, ReusableString.build("value"), MSG_LEN);

        // Assert
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a removed entry out to the union of whole-cache and key subscribers, excluding the origin")
    void shouldFanOutEntryRemovedExcludingOrigin() {
        // Arrange - sessionA subscribes to the whole cache, sessionB to the key, so the fan-out is their
        // union; the originating session (B) is excluded.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionB.id()).thenReturn(2L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        sut.subscribe(sessionB, cacheId, key, requestId("req-2"));
        RemoveCacheEntryResult<ReusableString, ReusableString> removeResult =
                new RemoveCacheEntryResult<>(cacheId, key);

        // Act
        sut.handleEntryRemoved(removeResult, egressBuffer, MSG_LEN, 2L);

        // Assert - only the whole-cache subscriber receives the update.
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(sessionB, never()).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics, times(1)).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a timer-driven entry removal out to all key subscribers without excluding any session")
    void shouldFanOutTimerEntryRemovedToAll() {
        // Arrange
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionB.id()).thenReturn(2L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        sut.subscribe(sessionB, cacheId, key, requestId("req-2"));
        RemoveCacheEntryResult<ReusableString, ReusableString> removeResult =
                new RemoveCacheEntryResult<>(cacheId, key);

        // Act
        sut.handleTimerEntryRemoved(removeResult, egressBuffer, MSG_LEN);

        // Assert
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(sessionB).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics, times(2)).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a counter update out to key subscribers")
    void shouldFanOutCounterUpdate() {
        // Arrange - only a key subscription, exercising the key-only fan-out path.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));

        // Act
        sut.handleCounterUpdated(cacheId, key, egressBuffer, MSG_LEN, 99L);

        // Assert
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a counter update out to whole-cache and key subscribers, excluding the origin")
    void shouldFanOutCounterUpdateExcludingOrigin() {
        // Arrange - a whole-cache subscriber (A) and a key subscriber (B) on the same counter; A is the origin.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionB.id()).thenReturn(2L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        sut.subscribe(sessionB, cacheId, key, requestId("req-2"));

        // Act
        sut.handleCounterUpdated(cacheId, key, egressBuffer, MSG_LEN, 1L);

        // Assert - only the key subscriber (B) receives the update.
        verify(sessionB).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(sessionA, never()).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics, times(1)).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a cache delete out to every session subscribed to the cache, excluding the origin")
    void shouldFanOutDeleteCacheExcludingOrigin() {
        // Arrange - a whole-cache subscriber (A) and a key subscriber (B) on the same cache; A is the origin.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionB.id()).thenReturn(2L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        sut.subscribe(sessionB, cacheId, key, requestId("req-2"));
        DeleteCacheResult<ReusableString> deleteResult = new DeleteCacheResult<>(cacheId);

        // Act
        sut.handleDeleteCache(deleteResult, egressBuffer, MSG_LEN, 1L);

        // Assert - only the key subscriber (B) receives the delete.
        verify(sessionB).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(sessionA, never()).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics, times(1)).onUpdatePublished();
    }

    @Test
    @DisplayName("Should fan a cache clear out to whole-cache subscribers")
    void shouldFanOutClearCache() {
        // Arrange - only a whole-cache subscription exists, exercising the no-key-match fan-out path.
        ReusableString cacheId = ReusableString.build("cache-1");
        when(sessionA.id()).thenReturn(1L);
        sut.subscribe(sessionA, cacheId, requestId("req-1"));
        ClearCacheResult<ReusableString> clearResult = new ClearCacheResult<>(cacheId);

        // Act
        sut.handleClearCache(clearResult, egressBuffer, MSG_LEN, 99L);

        // Assert
        verify(sessionA).offer(eq(egressBuffer), eq(0), eq(MSG_LEN));
        verify(metrics).onUpdatePublished();
    }

    @Test
    @DisplayName("Should idle and retry publishing when the session back-pressures the offer")
    void shouldIdleAndRetryOnBackPressure() {
        // Arrange - the first offer is rejected (back pressure), the second succeeds.
        ReusableString cacheId = ReusableString.build("cache-1");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        when(sessionA.offer(eq(egressBuffer), anyInt(), anyInt())).thenReturn(-1L, 0L);
        sut.subscribe(sessionA, cacheId, key, requestId("req-1"));

        // Act
        sut.handleCounterUpdated(cacheId, key, egressBuffer, MSG_LEN, 99L);

        // Assert
        verify(idleStrategy, times(1)).idle();
        verify(sessionA, times(2)).offer(eq(egressBuffer), anyInt(), anyInt());
        verify(metrics).onUpdatePublished();
    }

    @Test
    @DisplayName("Should remove every subscription for a session on close and update the active count")
    void shouldCleanUpSubscriptionsOnSessionClose() {
        // Arrange - sessionA holds one whole-cache and one key subscription across two caches.
        ReusableString cacheOne = ReusableString.build("cache-1");
        ReusableString cacheTwo = ReusableString.build("cache-2");
        ReusableString key = ReusableString.build("key-1");
        when(sessionA.id()).thenReturn(1L);
        sut.subscribe(sessionA, cacheOne, requestId("req-1"));
        sut.subscribe(sessionA, cacheTwo, key, requestId("req-2"));

        // Act
        sut.onSessionClose(sessionA);

        // Assert - both subscriptions are gone, the active count is driven back to zero and the close is recorded.
        assertFalse(sut.hasSubscriber(cacheOne, ReusableString.build("any-key")));
        assertFalse(sut.hasSubscriber(cacheTwo, key));
        verify(metrics).setActiveSubscriptions(0L);
        verify(metrics).onSessionClosed();
    }

    @Test
    @DisplayName("Should record a session close with no active subscriptions without touching the active count")
    void shouldRecordSessionCloseWithNoSubscriptions() {
        // Arrange
        when(sessionA.id()).thenReturn(1L);

        // Act
        sut.onSessionClose(sessionA);

        // Assert
        verify(metrics).onSessionClosed();
        verify(metrics, never()).setActiveSubscriptions(anyLong());
    }

    private static RequestId requestId(String text) {
        RequestId requestId = new RequestId();
        requestId.setRequestId(text);
        return requestId;
    }

    private CacheUnsubscribeRequestDetails<ReusableString> unsubscribeRequest(String requestId, String cacheId) {
        CacheUnsubscribeRequestDetails<ReusableString> details =
                new CacheUnsubscribeRequestDetails<>(new ReusableString());
        details.setRequestId(requestId);
        details.getCacheId().copyFrom(cacheId);
        return details;
    }
}
