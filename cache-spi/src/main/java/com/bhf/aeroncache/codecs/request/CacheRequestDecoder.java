package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.*;
import org.agrona.DirectBuffer;

public interface CacheRequestDecoder<I extends Reusable, K extends Reusable, V extends Reusable> {
    void decodeCacheSubscriptionRequest(DirectBuffer buffer, int offset, CacheSubscriptionRequestDetails<I, K> cacheSubscribeRequestDetails);

    void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<I> createCacheRequestDetails);

    void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<I> clearCacheRequestDetails);

    void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<I, K> removeCacheEntryRequestDetails);

    /**
     * Allocation-free variant of {@link #decodeRemoveCacheEntryRequest} that wraps the request's requestId
     * var-data onto {@code requestIdView} (zero-copy) instead of materializing it as a String, so the
     * requestId can be echoed straight back into the response. Used by the direct (non-bulk) remove path.
     */
    default void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<I, K> removeCacheEntryRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight remove decode is not supported for this cache type");
    }

    void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<I, K> cancelItemRemovalRequestDetails);

    /**
     * Allocation-free variant of {@link #decodeCancelItemRemovalRequest} that wraps the request's requestId
     * var-data onto {@code requestIdView} (zero-copy) instead of materializing it as a String, so the
     * requestId can be echoed straight back into the response. Used by the direct cancel-removal path.
     */
    default void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<I, K> cancelItemRemovalRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight cancel-removal decode is not supported for this cache type");
    }

    <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<I, K, VT> addCacheEntryRequestDetails);

    <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<I, K, VT> addCacheEntryRequestDetails, DirectBuffer requestIdView);

    <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<I, K, VT> patchValueRequestDetails);

    /**
     * Allocation-free variant of {@link #decodePatchValueRequest} that wraps the request's requestId
     * var-data onto {@code requestIdView} (zero-copy) instead of materializing it as a String, so the
     * requestId can be echoed straight back into the response. Used by the direct (non-bulk) patch path.
     */
    default <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<I, K, VT> patchValueRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight patch decode is not supported for this cache type");
    }

    void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<I, K> getCacheEntryRequestDetails);

    /**
     * Allocation-free variant of {@link #decodeGetCacheEntryRequest} that wraps the request's requestId
     * var-data onto {@code requestIdView} (zero-copy) instead of materializing it as a String, so the
     * requestId can be echoed straight back into the response. Used by the direct (non-bulk) get path.
     */
    void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<I, K> getCacheEntryRequestDetails, DirectBuffer requestIdView);

    void decodeGetAllCacheEntriesRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<I> getAllCacheEntriesRequestDetails);

    void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<I> getCacheHashRequestDetails);

    void decodeGetDeleteCacheRequest(DirectBuffer buffer, int offset, DeleteCacheRequestDetails<I> deleteCacheRequestDetails);

    void decodeGetCacheStatsRequest(DirectBuffer buffer, int offset, GetCacheStatsRequestDetails getCacheStatsRequestDetails);

    void decodeGetAllTimersRequest(DirectBuffer buffer, int offset, GetAllTimersRequestDetails getAllTimersRequestDetails);

    void decodeGetCacheUnsubscribeRequest(DirectBuffer buffer, int offset, CacheUnsubscribeRequestDetails<I> cacheUnsubscribeRequestDetails);

    void decodeBulkCacheOperationsRequest(DirectBuffer buffer, int offset, BulkCacheOpsRequestDetails<I,K,V> bulkCacheOpsRequestDetails);
}
