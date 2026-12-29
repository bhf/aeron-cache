package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import org.agrona.DirectBuffer;

import java.util.List;
import java.util.function.Consumer;

/**
 * An interface for sending and consuming the results of an AeronCache cluster request via Consumers.
 */
public interface CacheRequestConsumingPublisher<RI extends Reusable, RK extends Reusable, RV extends Reusable, BI, BK, BV> {
    /** Send a message to create a cache instance. Passes the result to the Consumer. */
    void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<RI>> consumer);

    /** Send a message to add a cache entry. */
    void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<RI, RK>> c);

    /** Send a message to get a cache entry. */
    void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<RI, RK, RV>> c);

    /** Send a message to delete a cache. */
    void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<RI>> consumer);

    /** Send a message to remove a cache entry. */
    void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<RI, RK>> c);

    /** Send a message to cancel a previously scheduled removal (TTL expiry) of a cache entry. */
    void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<RI, RK>> c);

    /** Send a message to patch (deep-merge) the value of a cache entry. */
    default void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("Patch value is not supported for this cache type");
    }

    /** Send a message to clear a cache. */
    void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<RI>> c);

    /** Send a message to get all cache items. */
    void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<RI, RK, RV>> c);

    /** Send a message to get the content hash of a cache, recomputed by the cluster if it is stale. */
    void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<RI>> c);

    /** Send a message to get all cache stats. */
    void getAllCacheStats(String requestId, Consumer<CacheStatsResult<RI>> c);

    /**
     * Send a message to get all pending TTL removal timers (for both caches and counter caches). Passes the result
     * to the Consumer.
     */
    void getAllTimers(String requestId, Consumer<AllTimersResult<RI, RK>> c);

    /** Send a message to subscribe to cache updates. */
    void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c);

    /** Send a message to subscribe to cache updates with per-cache subscription key and mode. */
    default void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c) {
        sendCacheSubscribe(requestId, cacheId, sendSnapshot, c);
    }

    /** Send a message to unsubscribe to cache updates. */
    void sendCacheUnsubscribe(String requestId, BI cacheId, Consumer<CacheUnsubscribeResult<RI>> c);

    /** Handle requests for bulk operations on the cache. */
    void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<RI, RK, RV>> consumer);

    /** Send a message to increment a counter and handle the result via a consumer. */
    default void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Increment counter is only supported for counter caches");
    }

    /** Send a message to decrement a counter and handle the result via a consumer. */
    default void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Decrement counter is only supported for counter caches");
    }

    /** Send a message to set a counter and handle the result via a consumer. */
    default void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Set counter is only supported for counter caches");
    }

    // Register-by-view overloads: keyed only on a zero-copy requestId view; only a byte-keyed store overrides them.

    default void sendCreateCache(DirectBuffer requestId, Consumer<CreateCacheResult<RI>> c) {
        throw new UnsupportedOperationException("View-keyed sendCreateCache not supported by this store");
    }

    default void clearCache(DirectBuffer requestId, Consumer<ClearCacheResult<RI>> c) {
        throw new UnsupportedOperationException("View-keyed clearCache not supported by this store");
    }

    default void deleteCache(DirectBuffer requestId, Consumer<DeleteCacheResult<RI>> c) {
        throw new UnsupportedOperationException("View-keyed deleteCache not supported by this store");
    }

    default void cancelItemRemoval(DirectBuffer requestId, Consumer<CancelItemRemovalResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed cancelItemRemoval not supported by this store");
    }

    default void getAllCacheStats(DirectBuffer requestId, Consumer<CacheStatsResult<RI>> c) {
        throw new UnsupportedOperationException("View-keyed getAllCacheStats not supported by this store");
    }

    default void getAllTimers(DirectBuffer requestId, Consumer<AllTimersResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed getAllTimers not supported by this store");
    }

    default void sendBulkOperationsRequest(DirectBuffer requestId, Consumer<BulkCacheOpsResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("View-keyed sendBulkOperationsRequest not supported by this store");
    }

    default void getCacheEntry(DirectBuffer requestId, Consumer<GetCacheEntryResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("View-keyed getCacheEntry not supported by this store");
    }

    default void addCacheEntry(DirectBuffer requestId, Consumer<AddCacheEntryResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed addCacheEntry not supported by this store");
    }

    default void removeCacheEntry(DirectBuffer requestId, Consumer<RemoveCacheEntryResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed removeCacheEntry not supported by this store");
    }

    default void patchValue(DirectBuffer requestId, Consumer<PatchValueResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("View-keyed patchValue not supported by this store");
    }

    default void getCacheEntries(DirectBuffer requestId, Consumer<GetAllCacheEntriesResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("View-keyed getCacheEntries not supported by this store");
    }

    default void getCacheHash(DirectBuffer requestId, Consumer<GetCacheHashResult<RI>> c) {
        throw new UnsupportedOperationException("View-keyed getCacheHash not supported by this store");
    }

    default void incrementCounter(DirectBuffer requestId, Consumer<IncrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed incrementCounter not supported by this store");
    }

    default void decrementCounter(DirectBuffer requestId, Consumer<DecrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed decrementCounter not supported by this store");
    }

    default void setCounter(DirectBuffer requestId, Consumer<SetCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("View-keyed setCounter not supported by this store");
    }
}
