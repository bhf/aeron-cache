package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;

import java.util.List;

/**
 * Blocking versions of {@link ClusterMessagePublisher}'s public API.
 */
public interface BlockingClusterRequestPublisher<BI, BK, BV> {
    /** Send a message to create a cache instance, block until you get a response. */
    void sendCreateCacheBlocking(String requestId, BI cacheId);

    /** Send a message to add a cache entry and block until you get the result back. */
    void addCacheEntryBlocking(String requestId, BI cacheId, BK key, BV value, long ttl);

    /** Send a message to get a cache entry synchronously. */
    void getCacheEntryBlocking(String requestId, BI cacheId, BK key);

    /** Send a message to clear a cache. Blocks until it gets a response. */
    void clearCacheBlocking(String requestId, BI cacheId);

    /** Send a message to delete a cache in a blocking manner. */
    void deleteCacheBlocking(String requestId, BI cacheId);

    /** Send a message to remove a cache entry in a blocking manner. */
    void removeCacheEntryBlocking(String requestId, BI cacheId, BK key);

    /** Send a message to cancel a previously scheduled removal of a cache entry in a blocking manner. */
    void cancelItemRemovalBlocking(String requestId, BI cacheId, BK key);

    /** Send a message to get all cache entries in a blocking manner. */
    void getCacheEntriesBlocking(String requestId, BI cacheId);

    /** Send bulk operations in a blocking manner. */
    void sendBulkOperationsBlocking(String requestId, BulkOpsRequest request);

    /** Send a message to get all cache stats from the cluster in a blocking manner. */
    void getAllCacheStatsBlocking(String requestId);

    /** Send a request to subscribe to cache updates in a blocking manner. */
    void sendCacheSubscribeBlocking(String requestId, List<BI> cacheId, boolean sendSnapshot);

    /** Send a request to unsubscribe to cache updates in a blocking manner. */
    void sendCacheUnsubscribeBlocking(String requestId, BI cacheId);
}
