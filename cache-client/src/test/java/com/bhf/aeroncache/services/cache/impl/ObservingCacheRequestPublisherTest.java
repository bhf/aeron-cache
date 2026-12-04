package com.bhf.aeroncache.services.cache.impl;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

/**
 * The {@link ObservingCacheRequestPublisher} is a thin decorator: every request method delegates to the
 * wrapped {@link CacheRequestPublisher}, the consumer-accepting overloads additionally register a one-shot
 * callback, and every {@code handle*} method routes the matching result back to that registered callback.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class ObservingCacheRequestPublisherTest {

    @Mock
    CacheRequestPublisher rbPublisher;

    ObservingCacheRequestPublisher sut;

    final String requestId = UUID.randomUUID().toString();
    final String cacheId = "cache-1";
    final String key = "someKey";
    final String value = "someValue";

    @BeforeEach
    void setup() {
        sut = new ObservingCacheRequestPublisher(rbPublisher);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate create cache and route the result to the registered callback")
    void shouldHandleCreateCache() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(CreateCacheResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.sendCreateCache(requestId, cacheId);
        sut.sendCreateCache(requestId, cacheId, consumer);
        sut.handleCacheCreated(result);

        // Assert
        verify(rbPublisher, times(2)).sendCreateCache(requestId, cacheId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate add cache entry and route the result to the registered callback")
    void shouldHandleAddCacheEntry() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(AddCacheEntryResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.addCacheEntry(requestId, cacheId, key, value, 0L);
        sut.addCacheEntry(requestId, cacheId, key, value, 0L, consumer);
        sut.handleCacheEntryCreated(result);

        // Assert
        verify(rbPublisher, times(2)).addCacheEntry(requestId, cacheId, key, value, 0L);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate get cache entry and route the result to the registered callback")
    void shouldHandleGetCacheEntry() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(GetCacheEntryResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.getCacheEntry(requestId, cacheId, key);
        sut.getCacheEntry(requestId, cacheId, key, consumer);
        sut.handleCacheEntryResult(result);

        // Assert
        verify(rbPublisher, times(2)).getCacheEntry(requestId, cacheId, key);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate clear cache and route the result to the registered callback")
    void shouldHandleClearCache() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(ClearCacheResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.clearCache(requestId, cacheId);
        sut.clearCache(requestId, cacheId, consumer);
        sut.handleCacheCleared(result);

        // Assert
        verify(rbPublisher, times(2)).clearCache(requestId, cacheId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate delete cache and route the result to the registered callback")
    void shouldHandleDeleteCache() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(DeleteCacheResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.deleteCache(requestId, cacheId);
        sut.deleteCache(requestId, cacheId, consumer);
        sut.handleCacheDeleted(result);

        // Assert
        verify(rbPublisher, times(2)).deleteCache(requestId, cacheId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate remove cache entry and route the result to the registered callback")
    void shouldHandleRemoveCacheEntry() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(RemoveCacheEntryResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.removeCacheEntry(requestId, cacheId, key);
        sut.removeCacheEntry(requestId, cacheId, key, consumer);
        sut.handleCacheEntryRemoved(result);

        // Assert
        verify(rbPublisher, times(2)).removeCacheEntry(requestId, cacheId, key);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate cancel item removal and route the result to the registered callback")
    void shouldHandleCancelItemRemoval() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(CancelItemRemovalResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.cancelItemRemoval(requestId, cacheId, key);
        sut.cancelItemRemoval(requestId, cacheId, key, consumer);
        sut.handleItemRemovalCancelled(result);

        // Assert
        verify(rbPublisher, times(2)).cancelItemRemoval(requestId, cacheId, key);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate patch value and route the result to the registered callback")
    void shouldHandlePatchValue() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(PatchValueResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.patchValue(requestId, cacheId, key, value);
        sut.patchValue(requestId, cacheId, key, value, consumer);
        sut.handleCacheEntryPatched(result);

        // Assert
        verify(rbPublisher, times(2)).patchValue(requestId, cacheId, key, value);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate get cache entries and route the end-of-batch result to the callback")
    void shouldHandleGetCacheEntries() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(GetAllCacheEntriesResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.isEndOfBatch()).thenReturn(true);

        // Act
        sut.getCacheEntries(requestId, cacheId);
        sut.getCacheEntries(requestId, cacheId, consumer);
        sut.handleAllCacheEntries(result);

        // Assert
        verify(rbPublisher, times(2)).getCacheEntries(requestId, cacheId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate get all cache stats and route the result to the callback")
    void shouldHandleAllCacheStats() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(CacheStatsResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.getAllCacheStats(requestId);
        sut.getAllCacheStats(requestId, consumer);
        sut.handleAllCacheStats(result);

        // Assert
        verify(rbPublisher, times(2)).getAllCacheStats(requestId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate get all timers and route the end-of-batch result to the callback")
    void shouldHandleAllTimers() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(AllTimersResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.isEndOfBatch()).thenReturn(true);

        // Act
        sut.getAllTimers(requestId);
        sut.getAllTimers(requestId, consumer);
        sut.handleAllTimers(result);

        // Assert
        verify(rbPublisher, times(2)).getAllTimers(requestId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate the plain and keyed subscribe overloads and route the EOB result to the callback")
    void shouldHandleCacheSubscribe() {
        // Arrange
        var consumer = mock(Consumer.class);
        var cacheIds = List.of(cacheId);
        var keys = List.of(key);
        var modes = List.of(SubscriptionMode.FULL);
        var result = mock(CacheSubscriptionResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.isEob()).thenReturn(true);

        // Act
        sut.sendCacheSubscribe(requestId, cacheIds, true);
        sut.sendCacheSubscribe(requestId, cacheIds, keys, modes, true);
        sut.sendCacheSubscribe(requestId, cacheIds, true, consumer);
        sut.sendCacheSubscribe(requestId, cacheIds, keys, modes, true, consumer);
        sut.handleCacheSubscribeResponse(result);

        // Assert
        verify(rbPublisher, times(2)).sendCacheSubscribe(requestId, cacheIds, true);
        verify(rbPublisher, times(2)).sendCacheSubscribe(requestId, cacheIds, keys, modes, true);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate cache unsubscribe and route the result to the callback")
    void shouldHandleCacheUnsubscribe() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(CacheUnsubscribeResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.sendCacheUnsubscribe(requestId, cacheId);
        sut.sendCacheUnsubscribe(requestId, cacheId, consumer);
        sut.handleCacheUnsubscribeResponse(result);

        // Assert
        verify(rbPublisher, times(2)).sendCacheUnsubscribe(requestId, cacheId);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate bulk operations and route the end-of-batch result to the callback")
    void shouldHandleBulkOperations() {
        // Arrange
        var consumer = mock(Consumer.class);
        var request = mock(BulkOpsRequest.class);
        var result = mock(BulkCacheOpsResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.isEndOfBatch()).thenReturn(true);

        // Act
        sut.sendBulkOperationsRequest(requestId, request);
        sut.sendBulkOperationsRequest(requestId, request, consumer);
        sut.handleBulkOperationsResult(result);

        // Assert
        verify(rbPublisher, times(2)).sendBulkOperationsRequest(requestId, request);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate increment counter and route the result to the callback")
    void shouldHandleIncrementCounter() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(IncrementCounterResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.incrementCounter(requestId, cacheId, key, 5L, 0L);
        sut.incrementCounter(requestId, cacheId, key, 5L, 0L, consumer);
        sut.handleCounterIncremented(result);

        // Assert
        verify(rbPublisher, times(2)).incrementCounter(requestId, cacheId, key, 5L, 0L);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate decrement counter and route the result to the callback")
    void shouldHandleDecrementCounter() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(DecrementCounterResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.decrementCounter(requestId, cacheId, key, 3L, 0L);
        sut.decrementCounter(requestId, cacheId, key, 3L, 0L, consumer);
        sut.handleCounterDecremented(result);

        // Assert
        verify(rbPublisher, times(2)).decrementCounter(requestId, cacheId, key, 3L, 0L);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should delegate set counter and route the result to the callback")
    void shouldHandleSetCounter() {
        // Arrange
        var consumer = mock(Consumer.class);
        var result = mock(SetCounterResult.class);
        when(result.getRequestId()).thenReturn(requestId);

        // Act
        sut.setCounter(requestId, cacheId, key, 7L, 0L);
        sut.setCounter(requestId, cacheId, key, 7L, 0L, consumer);
        sut.handleCounterSet(result);

        // Assert
        verify(rbPublisher, times(2)).setCounter(requestId, cacheId, key, 7L, 0L);
        verify(consumer).accept(result);
    }

    @Test
    @HappyPath
    @DisplayName("Should route an entry update result through without touching the wrapped publisher")
    void shouldHandleCacheEntryUpdated() {
        // Arrange
        var result = mock(CacheEntryUpdateResult.class);

        // Act
        sut.handleCacheEntryUpdated(result);

        // Assert
        verifyNoInteractions(rbPublisher);
    }

    @Test
    @HappyPath
    @DisplayName("Fluent on* registrations should return the same publisher and install the global callback")
    void shouldRegisterGlobalCallbacksFluently() {
        // Arrange
        var createConsumer = mock(Consumer.class);
        var addConsumer = mock(Consumer.class);
        var clearConsumer = mock(Consumer.class);
        var deleteConsumer = mock(Consumer.class);
        var removeConsumer = mock(Consumer.class);
        var cancelConsumer = mock(Consumer.class);
        var getConsumer = mock(Consumer.class);

        // Act
        var returned = sut
                .onCreateCache(createConsumer)
                .onAddCacheEntry(addConsumer)
                .onClearCache(clearConsumer)
                .onDeleteCache(deleteConsumer)
                .onRemoveCacheEntry(removeConsumer)
                .onItemRemovalCancelled(cancelConsumer)
                .onGetCacheEntry(getConsumer);

        var createResult = mock(CreateCacheResult.class);
        when(createResult.getRequestId()).thenReturn(requestId);
        sut.handleCacheCreated(createResult);

        // Assert
        assertSame(sut, returned);
        verify(createConsumer).accept(createResult);
    }
}
