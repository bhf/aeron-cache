package com.bhf.aeroncache.near;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import org.agrona.DirectBuffer;

import java.util.Set;

/**
 * Manages a set of named {@link NearCache}s holding values of type {@code V}, keeping them in sync
 * with cache update events.
 */
public interface NearCacheManager<V> {

    /** Point-read miss sentinel (compared by identity), distinct from a stored {@code null} value, which is a hit. */
    Object NEAR_CACHE_MISS = new Object();

    void put(String cacheId, String key, V value);

    boolean contains(String cacheId);

    NearCache<String, V> get(String cacheId);

    void handleCacheUpdate(CacheUpdateEvent<V> cacheUpdateEvent);

    /**
     * Apply a cache update from its decomposed fields rather than a {@link CacheUpdateEvent} record.
     *
     * <p>Equivalent to {@link #handleCacheUpdate(CacheUpdateEvent)} but allocation-free: the Aeron gateway
     * dispatches streaming updates through a reused flyweight ({@code GatewayStreamUpdate}) on its single
     * egress thread rather than allocating a record per event, so it feeds the near cache through this
     * overload to keep its hot path free of per-update garbage.
     *
     * @param cacheId   the cache the update applies to.
     * @param eventType the kind of update.
     * @param itemKey   the item key (may be {@code null} for cache-wide events).
     * @param itemValue the item value (may be {@code null}).
     */
    void handleCacheUpdate(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey, V itemValue);

    /**
     * The IDs of every cache currently held in the near cache.
     *
     * @return a snapshot of the warm cache IDs.
     */
    Set<String> cacheIds();

    /**
     * Drop the local copy of a cache, if present.
     *
     * @param cacheId the cache to remove.
     * @return true if a local copy existed and was removed.
     */
    boolean remove(String cacheId);

    /**
     * Zero-copy point read by byte-views over the inbound frame; returns the held value or {@link #NEAR_CACHE_MISS}.
     * Views are valid only for the duration of the call. This String-keyed default allocates; byte-keyed
     * implementations override it to probe their stores without materialising a String.
     */
    default Object getPointRead(DirectBuffer cacheIdView, DirectBuffer keyView) {
        final String cacheId = viewToString(cacheIdView);
        if (!contains(cacheId)) {
            return NEAR_CACHE_MISS;
        }
        final NearCache<String, V> local = get(cacheId);
        final String key = viewToString(keyView);
        return local != null && local.containsKey(key) ? local.get(key) : NEAR_CACHE_MISS;
    }

    /**
     * Apply a full-value (ADD_ITEM) update from byte-views (valid only for the duration of the call; {@code valueView}
     * may be {@code null}). This String-keyed default allocates; byte-keyed implementations copy the bytes in directly.
     */
    @SuppressWarnings("unchecked")
    default void putValueView(String cacheId, DirectBuffer keyView, DirectBuffer valueView) {
        put(cacheId, viewToString(keyView), (V) (valueView == null ? null : viewToString(valueView)));
    }

    /**
     * Fully zero-copy ADD_ITEM update with all of cacheId, key and value as byte-views (valid only for the duration
     * of the call; {@code valueView} may be {@code null}). This String-keyed default allocates.
     */
    default void putValueView(DirectBuffer cacheIdView, DirectBuffer keyView, DirectBuffer valueView) {
        putValueView(viewToString(cacheIdView), keyView, valueView);
    }

    private static String viewToString(DirectBuffer view) {
        final int length = view.capacity();
        return length == 0 ? "" : view.getStringWithoutLengthUtf8(0, length);
    }
}
