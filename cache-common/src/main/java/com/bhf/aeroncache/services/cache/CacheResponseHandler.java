package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;

/**
 * Handle responses from an Aeron Cache.
 */
public interface CacheResponseHandler<I extends Reusable, K extends Reusable, V extends Reusable> {
    /**
     * Handle a message indicating the value of a get operation on a particular key and delegate it to any relevant
     * consumer.
     */
    void handleCacheEntryResult(GetCacheEntryResult<I, K, V> getCacheEntryResult);

    /** Handle a message indicating the values of an entire cache and delegate it to any relevant consumer. */
    void handleAllCacheEntries(GetAllCacheEntriesResult<I, K, V> getCacheEntriesResult);

    /** Handle a message carrying the content hash of a cache and delegate it to any relevant consumer. */
    default void handleCacheHash(GetCacheHashResult<I> getCacheHashResult) {}

    /** Handle a message indicating a cache has been created and delegate it to any relevant consumer. */
    void handleCacheCreated(CreateCacheResult<I> createCacheResult);

    /** Handle a message indicating a cache entry has been created and delegate it to any relevant consumer. */
    void handleCacheEntryCreated(AddCacheEntryResult<I, K> addCacheEntryResult);

    /** Handle a message indicating a cache entry has been removed and delegate it to any relevant consumer. */
    void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult);

    /**
     * Handle a message indicating a scheduled cache entry removal has been cancelled and delegate it to any
     * relevant consumer.
     */
    default void handleItemRemovalCancelled(CancelItemRemovalResult<I, K> cancelItemRemovalResult) {}

    /** Handle a message indicating a cache entry has been patched and delegate it to any relevant consumer. */
    default void handleCacheEntryPatched(PatchValueResult<I, K, V> patchValueResult) {}

    /** Handle a message indicating a cache has been cleared and delegate it to any relevant consumer. */
    void handleCacheCleared(ClearCacheResult<I> clearCacheResult);

    /** Handle a message indicating a cache has been deleted and delegate it to any relevant consumer. */
    void handleCacheDeleted(DeleteCacheResult<I> deleteCacheResult);

    /** Handle a message with all cache stats, delegating it to any relevant consumer. */
    void handleAllCacheStats(CacheStatsResult<I> statsResult);

    /**
     * Handle a message with all pending TTL removal timers (for both caches and counter caches), delegating it to
     * any relevant consumer.
     */
    default void handleAllTimers(AllTimersResult<I, K> allTimersResult) {}

    /** Handle a message about a subscription request to a cache. */
    void handleCacheSubscribeResponse(CacheSubscriptionResult<I,K,V> cacheSubscriptionResult);

    /** Handle a message about an unsubscribe request to a cache. */
    void handleCacheUnsubscribeResponse(CacheUnsubscribeResult<I> cacheUnsubscribeResult);

    /** Handle a message about a cache entry being updated. */
    void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> cacheEntryUpdateResult);

    /** Handle a response on a bulk operation request. */
    void handleBulkOperationsResult(BulkCacheOpsResult<I,K,V> bulkCacheOpsResult);

    /** Handle a counter increment result. */
    default void handleCounterIncremented(IncrementCounterResult<I, K> result) {}

    /** Handle a counter decrement result. */
    default void handleCounterDecremented(DecrementCounterResult<I, K> result) {}

    /** Handle a set counter result. */
    default void handleCounterSet(SetCounterResult<I, K> result) {}

    /** Handle a counter cache entry result. */
    default void handleCounterCacheEntryResult(GetCacheEntryResult<I, K, ReusableLong> result) {}

    /** Handle all counter cache entries result. */
    default void handleAllCounterCacheEntries(GetAllCacheEntriesResult<I, K, ReusableLong> result) {}

    /** Handle a counter cache subscription response. */
    default void handleCounterCacheSubscribeResponse(CacheSubscriptionResult<I, K, ReusableLong> result) {}
}
