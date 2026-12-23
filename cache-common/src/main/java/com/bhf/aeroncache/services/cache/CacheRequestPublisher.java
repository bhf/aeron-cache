package com.bhf.aeroncache.services.cache;


import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import org.agrona.DirectBuffer;

import java.util.List;

/**
 * Requests that an Aeron Cache will handle.
 * @param <BI> Base index type.
 * @param <BK>  Base key type.
 * @param <BV>  Base value type.
 */
public interface CacheRequestPublisher<BI,BK,BV> {

    /** Send a message to create a cache instance. */
    void sendCreateCache(String requestId, BI cacheId);

    /** Send a message to add a cache entry in a non-blocking manner. */
    void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl);

    /** Send a message to get a cache entry. */
    void getCacheEntry(String requestId, BI cacheId, BK key);

    /** Send a message to clear a cache. */
    void clearCache(String requestId, BI cacheId);

    /** Send a message to delete a cache. */
    void deleteCache(String requestId, BI cacheId);

    /** Send a message to remove a cache entry. */
    void removeCacheEntry(String requestId, BI cacheId, BK key);

    /** Send a message to cancel a previously scheduled removal (TTL expiry) of a cache entry. */
    void cancelItemRemoval(String requestId, BI cacheId, BK key);

    /** Send a message to patch (deep-merge) the value of a cache entry. */
    default void patchValue(String requestId, BI cacheId, BK key, BV value) {
        throw new UnsupportedOperationException("Patch value is not supported for this cache type");
    }

    /**List<String>
     * Send a message to get all cache entries.
     *
     * @param requestId The Id of this request.
     * @param cacheId   The ID of the cache we're removing an entry from.
     */
    void getCacheEntries(String requestId, BI cacheId);

    /** Send a message to get the content hash of a cache, recomputed by the cluster if it is stale. */
    void getCacheHash(String requestId, BI cacheId);

    /** Send a message to get all cache stats from the cluster. */
    void getAllCacheStats(String requestId);

    /** Send a message to get all pending TTL removal timers (for both caches and counter caches) from the cluster. */
    void getAllTimers(String requestId);

    /** Send a request to subscribe to cache updates. */
    void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot);

    /** Send a request to subscribe to cache updates with per-cache subscription key and mode. */
    default void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot) {
        sendCacheSubscribe(requestId, cacheId, sendSnapshot);
    }

    /** Send a request to unsubscribe to cache updates. */
    void sendCacheUnsubscribe(String requestId, BI cacheId);

    /** Send a bulk operation request. */
    void sendBulkOperationsRequest(String requestId, BulkOpsRequest request);

    /** Send a message to increment a counter by a given amount. */
    default void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl) {
        throw new UnsupportedOperationException("Increment counter is only supported for counter caches");
    }

    /** Send a message to decrement a counter by a given amount. */
    default void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl) {
        throw new UnsupportedOperationException("Decrement counter is only supported for counter caches");
    }

    /** Send a message to set a counter to a given value. */
    default void setCounter(String requestId, BI cacheId, BK key, long value, long ttl) {
        throw new UnsupportedOperationException("Set counter is only supported for counter caches");
    }

    /*
     * Zero-copy forward overloads. The cacheId/key/value are passed as length-bounded DirectBuffer views (e.g.
     * wrapped straight off an inbound SBE message) and forwarded without being turned into BI/BK/BV or re-encoded
     * to UTF-8. requestId stays a String. Default to UnsupportedOperationException; a publisher on an
     * allocation-sensitive forward path overrides the ones it supports.
     */

    default void sendCreateCache(String requestId, DirectBuffer cacheId) {
        throw new UnsupportedOperationException("Zero-copy createCache not supported by this publisher");
    }

    default void addCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl) {
        throw new UnsupportedOperationException("Zero-copy addCacheEntry not supported by this publisher");
    }

    default void patchValue(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value) {
        throw new UnsupportedOperationException("Zero-copy patchValue not supported by this publisher");
    }

    default void removeCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key) {
        throw new UnsupportedOperationException("Zero-copy removeCacheEntry not supported by this publisher");
    }

    default void cancelItemRemoval(String requestId, DirectBuffer cacheId, DirectBuffer key) {
        throw new UnsupportedOperationException("Zero-copy cancelItemRemoval not supported by this publisher");
    }

    default void clearCache(String requestId, DirectBuffer cacheId) {
        throw new UnsupportedOperationException("Zero-copy clearCache not supported by this publisher");
    }

    default void deleteCache(String requestId, DirectBuffer cacheId) {
        throw new UnsupportedOperationException("Zero-copy deleteCache not supported by this publisher");
    }

    default void addCounterEntry(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl) {
        throw new UnsupportedOperationException("Zero-copy addCounterEntry is only supported for counter caches");
    }

    default void incrementCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl) {
        throw new UnsupportedOperationException("Zero-copy incrementCounter is only supported for counter caches");
    }

    default void decrementCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl) {
        throw new UnsupportedOperationException("Zero-copy decrementCounter is only supported for counter caches");
    }

    default void setCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long value, long ttl) {
        throw new UnsupportedOperationException("Zero-copy setCounter is only supported for counter caches");
    }

    /*
     * Full zero-copy forward overloads for the hot, byte-keyed ops: the requestId (correlationId) is also a
     * length-bounded DirectBuffer view, forwarded straight to the encoder's putRequestId with no String. Reads
     * (getCacheEntry/getCacheEntries/getCacheHash) only reach here on the non-near read path. Default to
     * UnsupportedOperationException; a publisher on an allocation-sensitive forward path overrides what it supports.
     */

    default void addCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl) {
        throw new UnsupportedOperationException("Zero-copy requestId addCacheEntry not supported by this publisher");
    }

    default void patchValue(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value) {
        throw new UnsupportedOperationException("Zero-copy requestId patchValue not supported by this publisher");
    }

    default void removeCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key) {
        throw new UnsupportedOperationException("Zero-copy requestId removeCacheEntry not supported by this publisher");
    }

    default void getCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheEntry not supported by this publisher");
    }

    default void getCacheEntries(DirectBuffer requestId, DirectBuffer cacheId) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheEntries not supported by this publisher");
    }

    default void getCacheHash(DirectBuffer requestId, DirectBuffer cacheId) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheHash not supported by this publisher");
    }

    default void addCounterEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl) {
        throw new UnsupportedOperationException("Zero-copy requestId addCounterEntry is only supported for counter caches");
    }

    default void incrementCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl) {
        throw new UnsupportedOperationException("Zero-copy requestId incrementCounter is only supported for counter caches");
    }

    default void decrementCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl) {
        throw new UnsupportedOperationException("Zero-copy requestId decrementCounter is only supported for counter caches");
    }

    default void setCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long value, long ttl) {
        throw new UnsupportedOperationException("Zero-copy requestId setCounter is only supported for counter caches");
    }
}
