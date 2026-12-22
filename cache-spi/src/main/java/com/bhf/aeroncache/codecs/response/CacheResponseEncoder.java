package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.*;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.Comparator;

public interface CacheResponseEncoder<I extends Reusable, K extends Reusable, V extends Reusable> {
    int encodeCacheCreationResult(I cacheId, CreateCacheResult<I> cacheCreationResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheCreationResult} that writes the echoed requestId
     * straight from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeCacheCreationResult(I cacheId, CreateCacheResult<I> cacheCreationResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight create encode is not supported for this cache type");
    }

    int encodeAddCacheEntryResult(I cacheId, K key, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeAddCacheEntryResult} that writes the echoed requestId
     * straight from {@code requestIdView} (the wrapped ingress bytes) via {@code putRequestId}, rather
     * than reading a {@link String} off the result. The requestId length is {@code requestIdView.capacity()}.
     */
    int encodeAddCacheEntryResult(I cacheId, K key, AddCacheEntryResult<I, K> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer);

    <VT extends Reusable> int encodeEntryUpdated(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeEntryUpdated} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}.
     */
    <VT extends Reusable> int encodeEntryUpdated(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer);

    /**
     * Encode an entry update message tagged as a patch (PATCH_ITEM) rather than a full add (ADD_ITEM).
     * Used to notify patch-mode subscribers.
     */
    default <VT extends Reusable> int encodeEntryPatched(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Patch subscriptions are not supported for this cache type");
    }

    /**
     * Allocation-free variant of {@link #encodeEntryPatched} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}.
     */
    default <VT extends Reusable> int encodeEntryPatched(K key, VT value, AddCacheEntryResult<I, K> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Patch subscriptions are not supported for this cache type");
    }

    <VT extends Reusable> int encodeCacheEntryResult(I cacheId, GetCacheEntryResult<I, K, VT> getCacheEntryResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheEntryResult} that writes the echoed requestId straight
     * from {@code requestIdView} (the wrapped ingress bytes) via {@code putRequestId}, rather than reading
     * a {@link String} off the result. The requestId length is {@code requestIdView.capacity()}.
     */
    <VT extends Reusable> int encodeCacheEntryResult(I cacheId, GetCacheEntryResult<I, K, VT> getCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer);

    <VT extends Reusable> int encodePatchValueResult(I cacheId, PatchValueResult<I, K, VT> patchValueResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodePatchValueResult} that writes the echoed requestId straight
     * from {@code requestIdView} (the wrapped ingress bytes) via {@code putRequestId}, rather than reading
     * a {@link String} off the result. The requestId length is {@code requestIdView.capacity()}.
     */
    default <VT extends Reusable> int encodePatchValueResult(I cacheId, PatchValueResult<I, K, VT> patchValueResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight patch encode is not supported for this cache type");
    }

    <VT extends Reusable> void encodeAllCacheEntriesResult(I cacheId, GetAllCacheEntriesResult<I, K, VT> getAllCacheEntriesResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);

    int encodeRemoveCacheEntryResult(I cacheId, K key, RemoveCacheEntryResult<I, K> removeCacheEntryResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeRemoveCacheEntryResult} that writes the echoed requestId
     * straight from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeRemoveCacheEntryResult(I cacheId, K key, RemoveCacheEntryResult<I, K> removeCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight remove encode is not supported for this cache type");
    }

    int encodeItemRemovalCancelled(I cacheId, K key, CancelItemRemovalResult<I, K> cancelItemRemovalResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeItemRemovalCancelled} that writes the echoed requestId
     * straight from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeItemRemovalCancelled(I cacheId, K key, CancelItemRemovalResult<I, K> cancelItemRemovalResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight cancel-removal encode is not supported for this cache type");
    }

    int encodeCacheCleared(I cacheId, ClearCacheResult<I> clearCacheResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheCleared} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeCacheCleared(I cacheId, ClearCacheResult<I> clearCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight clear encode is not supported for this cache type");
    }

    int encodeDeleteCache(I cacheId, DeleteCacheResult<I> deleteCacheResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeDeleteCache} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeDeleteCache(I cacheId, DeleteCacheResult<I> deleteCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight delete encode is not supported for this cache type");
    }

    int encodeCacheStatsResult(CacheStatsResult<I> cacheStatsResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheStatsResult} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeCacheStatsResult(CacheStatsResult<I> cacheStatsResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight stats encode is not supported for this cache type");
    }

    int encodeCacheHashResult(I cacheId, GetCacheHashResult<I> getCacheHashResult, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheHashResult} that writes the echoed requestId straight
     * from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeCacheHashResult(I cacheId, GetCacheHashResult<I> getCacheHashResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight get-hash encode is not supported for this cache type");
    }

    void encodeAllTimersResult(AllTimersResult<I, K> allTimersResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);

    <VT extends Reusable> void encodeCacheSubscriptionResult(CacheSubscriptionResult<I, K, VT> subscriptionRequestResult,
                                       MutableDirectBuffer egressBuffer, Comparator<K> keyComparator, HydratingPublicationConsumer consumer);

    int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<I> unsubscribeResponse, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variant of {@link #encodeCacheUnsubscribeResponse} that writes the echoed requestId
     * straight from {@code requestIdView} via {@code putRequestId}, rather than reading a String off the result.
     */
    default int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<I> unsubscribeResponse, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight unsubscribe encode is not supported for this cache type");
    }

    void encodeBulkOpsResponse(BulkCacheOpsResult<I,K,V> bulkCacheOpsResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer);
}
