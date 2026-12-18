package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.*;
import org.agrona.MutableDirectBuffer;

import java.util.Comparator;

public interface CacheResponseEncoder<I extends Reusable, K extends Reusable, V extends Reusable> {
    int encodeCacheCreationResult(I cacheId, CreateCacheResult<I> cacheCreationResult, MutableDirectBuffer egressBuffer);

    int encodeAddCacheEntryResult(I cacheId, K key, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer);

    <VT extends Reusable> int encodeEntryUpdated(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer);

    /**
     * Encode an entry update message tagged as a patch (PATCH_ITEM) rather than a full add (ADD_ITEM).
     * Used to notify patch-mode subscribers.
     */
    default <VT extends Reusable> int encodeEntryPatched(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Patch subscriptions are not supported for this cache type");
    }

    <VT extends Reusable> int encodeCacheEntryResult(I cacheId, GetCacheEntryResult<I, K, VT> getCacheEntryResult, MutableDirectBuffer egressBuffer);

    <VT extends Reusable> int encodePatchValueResult(I cacheId, PatchValueResult<I, K, VT> patchValueResult, MutableDirectBuffer egressBuffer);

    <VT extends Reusable> void encodeAllCacheEntriesResult(I cacheId, GetAllCacheEntriesResult<I, K, VT> getAllCacheEntriesResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);

    int encodeRemoveCacheEntryResult(I cacheId, K key, RemoveCacheEntryResult<I, K> removeCacheEntryResult, MutableDirectBuffer egressBuffer);

    int encodeItemRemovalCancelled(I cacheId, K key, CancelItemRemovalResult<I, K> cancelItemRemovalResult, MutableDirectBuffer egressBuffer);

    int encodeCacheCleared(I cacheId, ClearCacheResult<I> clearCacheResult, MutableDirectBuffer egressBuffer);

    int encodeDeleteCache(I cacheId, DeleteCacheResult<I> deleteCacheResult, MutableDirectBuffer egressBuffer);

    int encodeCacheStatsResult(CacheStatsResult<I> cacheStatsResult, MutableDirectBuffer egressBuffer);

    int encodeCacheHashResult(I cacheId, GetCacheHashResult<I> getCacheHashResult, MutableDirectBuffer egressBuffer);

    void encodeAllTimersResult(AllTimersResult<I, K> allTimersResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);

    <VT extends Reusable> void encodeCacheSubscriptionResult(CacheSubscriptionResult<I, K, VT> subscriptionRequestResult,
                                       MutableDirectBuffer egressBuffer, Comparator<K> keyComparator, HydratingPublicationConsumer consumer);

    int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<I> unsubscribeResponse, MutableDirectBuffer egressBuffer);

    void encodeBulkOpsResponse(BulkCacheOpsResult<I,K,V> bulkCacheOpsResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);
}
