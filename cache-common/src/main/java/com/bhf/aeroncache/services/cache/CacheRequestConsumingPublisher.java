package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;

import java.util.List;
import java.util.function.Consumer;

/**
 * An interface for sending and consuming the results of an AeronCache cluster request via Consumers.
 */
public interface CacheRequestConsumingPublisher<RI extends Reusable, RK extends Reusable, RV extends Reusable, BI, BK, BV> {
    /**
     * Send a message to create a cache instance.
     * Passes the result to the Consumer.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache to create.
     * @param consumer  The consumer of the result.
     */
    void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<RI>> consumer);

    /**
     * Send a message to add a cache entry.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're adding too.
     * @param key       The key to use.
     * @param value     The value to use.
     * @param c         The consumer that will handle the result.
     */
    void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<RI, RK>> c);

    /**
     * Send a message to get a cache entry.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're getting from.
     * @param key       The key to use.
     * @param c         The consumer to handle the result.
     */
    void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<RI, RK, RV>> c);

    /**
     * Send a message to delete a cache.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're deleting.
     */
    void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<RI>> consumer);

    /**
     * Send a message to remove a cache entry.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're removing an entry from.
     * @param key       The key of the entry we're removing.
     * @param c         The consumer that will handle the result.
     */
    void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<RI, RK>> c);

    /**
     * Send a message to cancel a previously scheduled removal (TTL expiry) of a cache entry.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache holding the entry.
     * @param key       The key of the entry whose scheduled removal we're cancelling.
     * @param c         The consumer that will handle the result.
     */
    void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<RI, RK>> c);

    /**
     * Send a message to patch (deep-merge) the value of a cache entry.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache holding the entry.
     * @param key       The key of the entry to patch.
     * @param value     The patch to merge into the existing value.
     * @param c         The consumer that will handle the result.
     */
    default void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<RI, RK, RV>> c) {
        throw new UnsupportedOperationException("Patch value is not supported for this cache type");
    }

    /**
     * Send a message to clear a cache.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're clearing.
     * @param c         The consumer that will handle the result.
     */
    void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<RI>> c);

    /**
     * Send a message to get all cache items.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we're getting an entry from.
     * @param c         The consumer that will handle the result.
     */
    void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<RI, RK, RV>> c);

    /**
     * Send a message to get the content hash of a cache, recomputed by the cluster if it is stale.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache whose content hash we want.
     * @param c         The consumer that will handle the result.
     */
    void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<RI>> c);

    /**
     * Send a message to get all cache stats.
     *
     * @param requestId The request ID.
     * @param c         The consumer that will handle the result.
     */
    void getAllCacheStats(String requestId, Consumer<CacheStatsResult<RI>> c);

    /**
     * Send a message to get all pending TTL removal timers (for both caches and counter caches).
     * Passes the result to the Consumer.
     *
     * @param requestId The request ID.
     * @param c         The consumer that will handle the result.
     */
    void getAllTimers(String requestId, Consumer<AllTimersResult<RI, RK>> c);

    /**
     * Send a message to subscribe to cache updates.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache to subscribe too.
     * @param c         The consumer that will handle the result.
     * @param sendSnapshot Whether to send a snapshot for initial state hydration.
     */
    void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c);

    /**
     * Send a message to subscribe to cache updates with per-cache subscription key and mode.
     *
     * @param requestId    The request ID.
     * @param cacheId      The IDs of the caches to subscribe too.
     * @param keys         Parallel list of subscription keys; a {@code null} entry (or {@code null} list) means whole-cache.
     * @param modes        Parallel list of subscription modes; a {@code null} list means {@link SubscriptionMode#FULL}.
     * @param sendSnapshot Whether to send a snapshot for initial state hydration.
     * @param c            The consumer that will handle the result.
     */
    default void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c) {
        sendCacheSubscribe(requestId, cacheId, sendSnapshot, c);
    }

    /**
     * Send a message to unsubscribe to cache updates.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache to unsubscribe from.
     * @param c         The consumer that will handle the result.
     */
    void sendCacheUnsubscribe(String requestId, BI cacheId, Consumer<CacheUnsubscribeResult<RI>> c);

    /**
     * Handle requests for bulk operations on the cache.
     *
     * @param requestId The request ID.
     * @param request   The details of the bulk request
     * @param consumer  The consumer that will handle the result.
     */
    void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<RI, RK, RV>> consumer);

    /**
     * Send a message to increment a counter and handle the result via a consumer.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the counter cache.
     * @param key       The key of the counter to increment.
     * @param amount    The amount to increment the counter by.
     * @param ttl       The time to live for the counter entry.
     * @param c         The consumer that will handle the result.
     */
    default void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Increment counter is only supported for counter caches");
    }

    /**
     * Send a message to decrement a counter and handle the result via a consumer.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the counter cache.
     * @param key       The key of the counter to decrement.
     * @param amount    The amount to decrement the counter by.
     * @param ttl       The time to live for the counter entry.
     * @param c         The consumer that will handle the result.
     */
    default void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Decrement counter is only supported for counter caches");
    }

    /**
     * Send a message to set a counter and handle the result via a consumer.
     *
     * @param requestId The request ID.
     * @param cacheId   The ID of the counter cache.
     * @param key       The key of the counter to set.
     * @param value     The value to set the counter to.
     * @param ttl       The time to live for the counter entry.
     * @param c         The consumer that will handle the result.
     */
    default void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<RI, RK>> c) {
        throw new UnsupportedOperationException("Set counter is only supported for counter caches");
    }
}
