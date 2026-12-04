package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.results.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class GroupedResponseHandlerTest {

    @Mock
    CacheResponseHandler first;

    @Mock
    CacheResponseHandler second;

    GroupedResponseHandler sut;

    @BeforeEach
    void setup() {
        sut = new GroupedResponseHandler(List.of(first, second));
    }

    @Test
    @HappyPath
    @DisplayName("Should fan every cache response out to each delegate handler in the group")
    void shouldFanEveryResponseOutToEachDelegate() {
        // Arrange
        var cacheEntryResult = mock(GetCacheEntryResult.class);
        var allEntriesResult = mock(GetAllCacheEntriesResult.class);
        var createCacheResult = mock(CreateCacheResult.class);
        var addEntryResult = mock(AddCacheEntryResult.class);
        var removeEntryResult = mock(RemoveCacheEntryResult.class);
        var cancelRemovalResult = mock(CancelItemRemovalResult.class);
        var patchResult = mock(PatchValueResult.class);
        var clearResult = mock(ClearCacheResult.class);
        var deleteResult = mock(DeleteCacheResult.class);
        var statsResult = mock(CacheStatsResult.class);
        var timersResult = mock(AllTimersResult.class);
        var subscribeResult = mock(CacheSubscriptionResult.class);
        var unsubscribeResult = mock(CacheUnsubscribeResult.class);
        var updateResult = mock(CacheEntryUpdateResult.class);
        var bulkResult = mock(BulkCacheOpsResult.class);
        var incrementResult = mock(IncrementCounterResult.class);
        var decrementResult = mock(DecrementCounterResult.class);
        var setCounterResult = mock(SetCounterResult.class);

        // Act
        sut.handleCacheEntryResult(cacheEntryResult);
        sut.handleAllCacheEntries(allEntriesResult);
        sut.handleCacheCreated(createCacheResult);
        sut.handleCacheEntryCreated(addEntryResult);
        sut.handleCacheEntryRemoved(removeEntryResult);
        sut.handleItemRemovalCancelled(cancelRemovalResult);
        sut.handleCacheEntryPatched(patchResult);
        sut.handleCacheCleared(clearResult);
        sut.handleCacheDeleted(deleteResult);
        sut.handleAllCacheStats(statsResult);
        sut.handleAllTimers(timersResult);
        sut.handleCacheSubscribeResponse(subscribeResult);
        sut.handleCacheUnsubscribeResponse(unsubscribeResult);
        sut.handleCacheEntryUpdated(updateResult);
        sut.handleBulkOperationsResult(bulkResult);
        sut.handleCounterIncremented(incrementResult);
        sut.handleCounterDecremented(decrementResult);
        sut.handleCounterSet(setCounterResult);

        // Assert
        for (CacheResponseHandler handler : List.of(first, second)) {
            verify(handler).handleCacheEntryResult(cacheEntryResult);
            verify(handler).handleAllCacheEntries(allEntriesResult);
            verify(handler).handleCacheCreated(createCacheResult);
            verify(handler).handleCacheEntryCreated(addEntryResult);
            verify(handler).handleCacheEntryRemoved(removeEntryResult);
            verify(handler).handleItemRemovalCancelled(cancelRemovalResult);
            verify(handler).handleCacheEntryPatched(patchResult);
            verify(handler).handleCacheCleared(clearResult);
            verify(handler).handleCacheDeleted(deleteResult);
            verify(handler).handleAllCacheStats(statsResult);
            verify(handler).handleAllTimers(timersResult);
            verify(handler).handleCacheSubscribeResponse(subscribeResult);
            verify(handler).handleCacheUnsubscribeResponse(unsubscribeResult);
            verify(handler).handleCacheEntryUpdated(updateResult);
            verify(handler).handleBulkOperationsResult(bulkResult);
            verify(handler).handleCounterIncremented(incrementResult);
            verify(handler).handleCounterDecremented(decrementResult);
            verify(handler).handleCounterSet(setCounterResult);
        }
    }

    @Test
    @DisplayName("Should not fail when the handler group is empty")
    void shouldNotFailWhenGroupIsEmpty() {
        // Arrange
        sut = new GroupedResponseHandler(List.of());

        // Act / Assert - no delegate to receive the call, and no exception expected
        sut.handleCacheCreated(mock(CreateCacheResult.class));
    }
}
