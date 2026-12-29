package com.bhf.aeroncache.services.cache.impl;

import org.agrona.DirectBuffer;
import java.util.function.BiConsumer;
import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.results.*;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;

import static org.mockito.Mockito.*;

class CacheResponseBytesMapObserversTest {

    CacheResponseBytesMapObservers sut;

    @BeforeEach
    void setup() {
        sut = new CacheResponseBytesMapObservers(false);
    }

    /** A byte-backed id, exactly as the zero-copy decoder leaves it on a decoded result (no String materialised). */
    private static RequestId byteBacked(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        RequestId rid = new RequestId();
        rid.wrapRequestId(new UnsafeBuffer(bytes), 0, bytes.length);
        return rid;
    }

    @Test
    @DisplayName("Byte-backed response correlates a one-shot get observer by byte probe, then removes it")
    @HappyPath
    @SuppressWarnings("unchecked")
    void byteBackedResponseCorrelatesGetObserver() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        Consumer<GetCacheEntryResult> consumer = Mockito.mock(Consumer.class);
        sut.getCacheEntry(requestId, "cacheId", "key", consumer);

        var result = Mockito.mock(GetCacheEntryResult.class);
        when(result.requestId()).thenReturn(byteBacked(requestId));

        // Act
        sut.handleCacheEntryResult(result);
        sut.handleCacheEntryResult(result);

        // Assert
        verify(consumer, times(1)).accept(any(GetCacheEntryResult.class));
        verify(result, never()).getRequestId();
    }

    @Test
    @DisplayName("A response whose id does not match any registration does not fire")
    void unmatchedResponseDoesNotFire() {
        // Arrange
        Consumer<GetCacheEntryResult> consumer = Mockito.mock(Consumer.class);
        sut.getCacheEntry(UUID.randomUUID().toString(), "cacheId", "key", consumer);

        var result = Mockito.mock(GetCacheEntryResult.class);
        when(result.requestId()).thenReturn(byteBacked(UUID.randomUUID().toString()));

        // Act
        sut.handleCacheEntryResult(result);

        // Assert
        verify(consumer, never()).accept(any());
    }

    @Test
    @DisplayName("A String-backed id (e.g. gateway-generated) still correlates via the fallback probe")
    @HappyPath
    @SuppressWarnings("unchecked")
    void stringBackedResponseCorrelatesViaFallback() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        Consumer<AddCacheEntryResult> consumer = Mockito.mock(Consumer.class);
        sut.addCacheEntry(requestId, "cacheId", "key", "value", 0, consumer);

        var stringId = new RequestId();
        stringId.setRequestId(requestId);
        var result = Mockito.mock(AddCacheEntryResult.class);
        when(result.requestId()).thenReturn(stringId);

        // Act
        sut.handleCacheEntryCreated(result);

        // Assert
        verify(consumer, times(1)).accept(any(AddCacheEntryResult.class));
    }

    @Test
    @DisplayName("Batch all-entries observer is retained until the end-of-batch response")
    @HappyPath
    @SuppressWarnings("unchecked")
    void batchObserverRetainedUntilEndOfBatch() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        Consumer<GetAllCacheEntriesResult> consumer = Mockito.mock(Consumer.class);
        sut.getCacheEntries(requestId, "cacheId", consumer);

        var mid = Mockito.mock(GetAllCacheEntriesResult.class);
        when(mid.requestId()).thenReturn(byteBacked(requestId));
        when(mid.isEndOfBatch()).thenReturn(false);

        var end = Mockito.mock(GetAllCacheEntriesResult.class);
        when(end.requestId()).thenReturn(byteBacked(requestId));
        when(end.isEndOfBatch()).thenReturn(true);

        // Act
        sut.handleAllCacheEntries(mid);
        sut.handleAllCacheEntries(end);
        sut.handleAllCacheEntries(end); // after EOB the observer is gone

        // Assert
        verify(consumer, times(1)).accept(mid);
        verify(consumer, times(1)).accept(end);
    }

    @Test
    @DisplayName("Counter increment response correlates by byte probe")
    @HappyPath
    @SuppressWarnings("unchecked")
    void counterIncrementCorrelates() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        Consumer<IncrementCounterResult> consumer = Mockito.mock(Consumer.class);
        sut.incrementCounter(requestId, "cacheId", "key", 1, 0, consumer);

        var result = Mockito.mock(IncrementCounterResult.class);
        when(result.requestId()).thenReturn(byteBacked(requestId));

        // Act
        sut.handleCounterIncremented(result);

        // Assert
        verify(consumer, times(1)).accept(any(IncrementCounterResult.class));
    }

    /** A length-bounded view (capacity == length) over the UTF-8 bytes of {@code s}, as the gateway forwards. */
    private static UnsafeBuffer view(String s) {
        return new UnsafeBuffer(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Register-by-view: a view-keyed get observer correlates a byte-backed response, no String decode")
    @HappyPath
    @SuppressWarnings("unchecked")
    void registerByViewCorrelatesGetObserver() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        Consumer<GetCacheEntryResult> consumer = Mockito.mock(Consumer.class);
        sut.getCacheEntry(view(requestId), consumer);

        var result = Mockito.mock(GetCacheEntryResult.class);
        when(result.requestId()).thenReturn(byteBacked(requestId));

        // Act
        sut.handleCacheEntryResult(result);
        sut.handleCacheEntryResult(result);

        // Assert
        verify(consumer, times(1)).accept(any(GetCacheEntryResult.class));
        verify(result, never()).getRequestId();
    }

    @Test
    @DisplayName("Register-by-view: the owning key outlives the transient view it was copied from")
    @HappyPath
    @SuppressWarnings("unchecked")
    void registerByViewCopiesOwningKey() {
        // Arrange
        var requestId = UUID.randomUUID().toString();
        var reused = view(requestId);
        Consumer<SetCounterResult> consumer = Mockito.mock(Consumer.class);
        sut.setCounter(reused, consumer);
        // Scribble over the source buffer: a view-keyed registration must have copied the bytes into an owning key.
        reused.setMemory(0, reused.capacity(), (byte) '?');

        var result = Mockito.mock(SetCounterResult.class);
        when(result.requestId()).thenReturn(byteBacked(requestId));

        // Act
        sut.handleCounterSet(result);

        // Assert
        verify(consumer, times(1)).accept(any(SetCounterResult.class));
    }

    @Test
    @DisplayName("Lifecycle, cancel, admin and bulk responses correlate by bytes, however they were registered")
    @SuppressWarnings("unchecked")
    void remainingOperationsCorrelateByBytes() {
        correlates("create", CreateCacheResult.class, (id, c) -> sut.sendCreateCache(id, "cache", c),
                (id, c) -> sut.sendCreateCache(id, c), sut::handleCacheCreated);
        correlates("clear", ClearCacheResult.class, (id, c) -> sut.clearCache(id, "cache", c),
                (id, c) -> sut.clearCache(id, c), sut::handleCacheCleared);
        correlates("delete", DeleteCacheResult.class, (id, c) -> sut.deleteCache(id, "cache", c),
                (id, c) -> sut.deleteCache(id, c), sut::handleCacheDeleted);
        correlates("cancel", CancelItemRemovalResult.class, (id, c) -> sut.cancelItemRemoval(id, "cache", "key", c),
                (id, c) -> sut.cancelItemRemoval(id, c), sut::handleItemRemovalCancelled);
        correlates("stats", CacheStatsResult.class, (id, c) -> sut.getAllCacheStats(id, c),
                (id, c) -> sut.getAllCacheStats(id, c), sut::handleAllCacheStats);
    }

    @Test
    @DisplayName("Timers and bulk observers registered by bytes are kept until the end of the batch")
    @SuppressWarnings("unchecked")
    void batchedObserversRegisteredByBytes() {
        Consumer<AllTimersResult> timers = Mockito.mock(Consumer.class);
        Consumer<BulkCacheOpsResult> bulk = Mockito.mock(Consumer.class);
        sut.getAllTimers(byteBacked("id").asBytes(), timers);
        sut.sendBulkOperationsRequest(byteBacked("id").asBytes(), bulk);

        for (boolean last : new boolean[]{false, true, true}) {
            var timersResult = Mockito.mock(AllTimersResult.class);
            when(timersResult.requestId()).thenReturn(byteBacked("id"));
            when(timersResult.isEndOfBatch()).thenReturn(last);
            sut.handleAllTimers(timersResult);
            var bulkResult = Mockito.mock(BulkCacheOpsResult.class);
            when(bulkResult.requestId()).thenReturn(byteBacked("id"));
            when(bulkResult.isEndOfBatch()).thenReturn(last);
            sut.handleBulkOperationsResult(bulkResult);
        }

        verify(timers, times(2)).accept(any());
        verify(bulk, times(2)).accept(any());
    }

    @SuppressWarnings("unchecked")
    private static <T extends com.bhf.aeroncache.models.Reusable> void correlates(
            String id, Class<T> type, BiConsumer<String, Consumer> byText, BiConsumer<DirectBuffer, Consumer> byBytes,
            Consumer<T> handle) {
        var result = Mockito.mock(type, invocation -> invocation.getMethod().getName().equals("requestId")
                ? byteBacked(id) : Mockito.RETURNS_DEFAULTS.answer(invocation));
        Consumer<T> consumer = Mockito.mock(Consumer.class);

        byText.accept(id, consumer);
        handle.accept(result);
        handle.accept(result);
        verify(consumer, times(1)).accept(result);

        byBytes.accept(byteBacked(id).asBytes(), consumer);
        handle.accept(result);
        handle.accept(result);
        verify(consumer, times(2)).accept(result);
    }
}
