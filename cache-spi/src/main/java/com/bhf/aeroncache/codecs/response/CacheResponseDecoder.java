package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import org.agrona.DirectBuffer;

public interface CacheResponseDecoder<I extends Reusable, K extends Reusable, V extends Reusable> {
    void decodeCacheCreated(DirectBuffer buffer, int offset, CreateCacheResult<I> createCacheResult);

    void decodeAllCacheEntriesResult(DirectBuffer buffer, int offset, GetAllCacheEntriesResult<I, K, V> getCacheEntriesResult);

    void decodeCacheHashResult(DirectBuffer buffer, int offset, GetCacheHashResult<I> getCacheHashResult);

    void decodeGetCacheEntryResult(DirectBuffer buffer, int offset, GetCacheEntryResult<I, K, V> getCacheEntryResult);

    void decodeAddCacheEntryResult(DirectBuffer buffer, int offset, AddCacheEntryResult<I, K> addCacheEntryResult);

    void decodeCacheEntryRemoved(DirectBuffer buffer, int offset, RemoveCacheEntryResult<I, K> removeCacheEntryResult);

    void decodeItemRemovalCancelled(DirectBuffer buffer, int offset, CancelItemRemovalResult<I, K> cancelItemRemovalResult);

    void decodePatchValueResult(DirectBuffer buffer, int offset, PatchValueResult<I, K, V> patchValueResult);

    void decodeCacheCleared(DirectBuffer buffer, int offset, ClearCacheResult<I> clearCacheResult);

    void decodeCacheDeleted(DirectBuffer buffer, int offset, DeleteCacheResult<I> deleteCacheResult);

    void decodeAllCacheStatsResult(DirectBuffer buffer, int offset, CacheStatsResult<I> cacheStatsResult);

    void decodeAllTimersResult(DirectBuffer buffer, int offset, AllTimersResult<I, K> allTimersResult);

    void decodeCacheSubscribeResult(DirectBuffer buffer, int offset, CacheSubscriptionResult<I,K,V> cacheSubscriptionResult);

    void decodeCacheUnsubscribeResult(DirectBuffer buffer, int offset, CacheUnsubscribeResult<I> cacheUnsubscribeResult);

    void decodeCacheEntryUpdated(DirectBuffer buffer, int offset, CacheEntryUpdateResult<I, K, V> cacheEntryUpdateResult);

    void decodeBulkCacheOpsResult(DirectBuffer buffer, int offset, BulkCacheOpsResult<I, K, V> bulkCacheOpsResult);
}
