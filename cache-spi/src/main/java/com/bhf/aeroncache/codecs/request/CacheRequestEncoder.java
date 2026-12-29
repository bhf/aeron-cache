package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.ArrayList;
import java.util.List;

public interface CacheRequestEncoder<I, K, V> {
    int encodeCreateCacheRequest(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    int encodeAddCacheEntry(String requestId, I cacheId, K key, V value, long ttl, MutableDirectBuffer msgBuffer);

    int encodeGetCacheEntry(String requestId, I cacheId, K key, MutableDirectBuffer msgBuffer);

    int encodeClearCache(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    int encodeDeleteCache(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    int encodeRemoveCacheEntry(String requestId, I cacheId, K key, MutableDirectBuffer msgBuffer);

    int encodeCancelItemRemoval(String requestId, I cacheId, K key, MutableDirectBuffer msgBuffer);

    int encodePatchValue(String requestId, I cacheId, K key, V value, MutableDirectBuffer msgBuffer);

    int encodeGetCacheEntries(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    int encodeGetCacheHash(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    /*
     * Zero-copy overloads: cacheId/key/value travel as length-bounded DirectBuffer views (offset 0, length ==
     * capacity) written straight through with no String and no UTF-8 re-encode. requestId stays a String (it is the
     * async response key). Default throws; only encoders on the allocation-sensitive forward path override them.
     */

    default int encodeCreateCacheRequest(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy createCache not supported by this encoder");
    }

    default int encodeAddCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy addCacheEntry not supported by this encoder");
    }

    default int encodePatchValue(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy patchValue not supported by this encoder");
    }

    default int encodeRemoveCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy removeCacheEntry not supported by this encoder");
    }

    default int encodeCancelItemRemoval(String requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy cancelItemRemoval not supported by this encoder");
    }

    default int encodeClearCache(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy clearCache not supported by this encoder");
    }

    default int encodeDeleteCache(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy deleteCache not supported by this encoder");
    }

    /*
     * Full zero-copy overloads: requestId also travels as a DirectBuffer view, written in the same var-data call
     * order as the String counterpart (SBE var-data must be written in field order).
     */

    default int encodeAddCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId addCacheEntry not supported by this encoder");
    }

    default int encodePatchValue(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId patchValue not supported by this encoder");
    }

    default int encodeRemoveCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId removeCacheEntry not supported by this encoder");
    }

    default int encodeGetCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheEntry not supported by this encoder");
    }

    default int encodeGetCacheEntries(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheEntries not supported by this encoder");
    }

    default int encodeGetCacheHash(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId getCacheHash not supported by this encoder");
    }

    default int encodeCreateCacheRequest(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId createCache not supported by this encoder");
    }

    default int encodeClearCache(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId clearCache not supported by this encoder");
    }

    default int encodeDeleteCache(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId deleteCache not supported by this encoder");
    }

    default int encodeCancelItemRemoval(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId cancelItemRemoval not supported by this encoder");
    }

    default int encodeGetAllCacheStats(DirectBuffer requestId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId getAllCacheStats not supported by this encoder");
    }

    default int encodeGetAllTimers(DirectBuffer requestId, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId getAllTimers not supported by this encoder");
    }

    default int encodeBulkOperations(DirectBuffer requestId, BulkOpsRequest request, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId bulkOperations not supported by this encoder");
    }

    /**
     * Encode a whole-cache subscription request in {@link SubscriptionMode#FULL} mode. Delegates to the
     * key/mode aware overload with {@code null} keys (whole-cache) and {@link SubscriptionMode#FULL} modes.
     */
    default int encodeCacheSubscribe(String requestId, List<I> cacheId, boolean sendSnapshot, MutableDirectBuffer msgBuffer) {
        int n = cacheId.size();
        List<K> keys = new ArrayList<>(n);
        List<SubscriptionMode> modes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            keys.add(null);
            modes.add(SubscriptionMode.FULL);
        }
        return encodeCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, msgBuffer);
    }

    /**
     * Encode a cache subscription request supporting per-cache subscription key and mode.
     *
     * @param requestId    The request ID.
     * @param cacheId      The caches to subscribe to.
     * @param keys         Parallel list of subscription keys; a {@code null} entry means a whole-cache subscription.
     * @param modes        Parallel list of subscription modes ({@link SubscriptionMode#FULL} or {@link SubscriptionMode#PATCH}).
     * @param sendSnapshot Whether to request an initial snapshot.
     * @param msgBuffer    The buffer to encode into.
     * @return The encoded length.
     */
    int encodeCacheSubscribe(String requestId, List<I> cacheId, List<K> keys, List<SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer msgBuffer);

    int encodeCacheUnsubscribe(String requestId, I cacheId, MutableDirectBuffer msgBuffer);

    int encodeGetAllCacheStats(String requestId, MutableDirectBuffer msgBuffer);

    int encodeGetAllTimers(String requestId, MutableDirectBuffer msgBuffer);

    int encodeBulkOperations(String requestId, BulkOpsRequest request, MutableDirectBuffer msgBuffer);
}
