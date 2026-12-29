package com.bhf.aeroncache.services.subscription;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.results.*;
import io.aeron.cluster.service.ClientSession;
import org.agrona.MutableDirectBuffer;

/**
 * Service for subscribing to caches.
 */
public interface CacheSubscriptionService<I extends Reusable, K extends Reusable, V extends Reusable> {

    CacheSubscriptionResult<I,K,V> subscribe(ClientSession session, I cacheId, RequestId requestId);

    CacheSubscriptionResult<I,K,V> subscribe(ClientSession session, I cacheId, K key, RequestId requestId);

    /**
     * Remove all of a session's subscriptions to a cache: its whole-cache subscription and any key subscriptions.
     *
     * @param requestDetails The request naming the cache.
     * @param session        The session to unsubscribe.
     * @return the result, successful if at least one subscription was removed.
     */
    CacheUnsubscribeResult<I> unsubscribe(CacheUnsubscribeRequestDetails<I> requestDetails, ClientSession session);

    void handleDeleteCache(DeleteCacheResult<I> requestDetails, MutableDirectBuffer egressBuffer, int length, long excludeSessionId);

    void handleClearCache(ClearCacheResult<I> clearCacheResult, MutableDirectBuffer egressBuffer, int length, long excludeSessionId);

    void handleEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult, MutableDirectBuffer egressBuffer, int length, long excludeSessionId);

    void handleTimerEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult, MutableDirectBuffer egressBuffer, int length);

    <CT extends Reusable> void handleEntryAdded(AddCacheEntryResult<I, K> addCacheEntryResult, MutableDirectBuffer egressBuffer, K key, CT value, int length);

    /**
     * Send a counter's new value to its subscribers.
     *
     * @param excludeSessionId The session to skip: the one that requested the change, which already gets this same
     *                         message as its response.
     */
    void handleCounterUpdated(I cacheId, K key, MutableDirectBuffer egressBuffer, int length, long excludeSessionId);

    /**
     * Determine whether any session is subscribed to updates for the given cache/key,
     * either through a whole-cache subscription or a key-specific subscription.
     *
     * @param cacheId The cache ID.
     * @param key     The key.
     * @return {@code true} if at least one session would receive an update for this key.
     */
    boolean hasSubscriber(I cacheId, K key);

    void onSessionClose(ClientSession session);
}
