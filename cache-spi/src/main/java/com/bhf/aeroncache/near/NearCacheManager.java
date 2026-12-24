package com.bhf.aeroncache.near;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import org.agrona.DirectBuffer;

import java.util.Set;

/**
 * Manages a set of named {@link NearCache}s holding values of type {@code V}, keeping them in sync
 * with cache update events.
 */
public interface NearCacheManager<V> {

    /**
     * Returned by {@link #getPointRead} to mean "no value served" - the cache is not warm or the key is absent -
     * as distinct from a stored {@code null} value, which is a hit. A shared sentinel, compared by identity.
     */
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
     * Zero-copy point read: look up {@code (cacheId, key)} by byte-views over the inbound request frame and return
     * the value held locally, or {@link #NEAR_CACHE_MISS} when the cache is not warm or the key is absent.
     *
     * <p>A byte-keyed implementation probes its stores by content without materialising either id as a String,
     * which is what keeps the gateway's hot near-cache read path allocation-free. This default bridges to the
     * String-keyed methods (allocating a String per id) for String-backed implementations, which are never on
     * that hot path.
     *
     * @param cacheIdView a view over the request's cacheId bytes (valid only for the duration of the call).
     * @param keyView     a view over the request's key bytes (valid only for the duration of the call).
     * @return the held value (possibly {@code null}), or {@link #NEAR_CACHE_MISS}.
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
     * Apply a full-value (ADD_ITEM) update whose value is supplied as a byte-view over the egress frame, so a
     * byte-keyed implementation can copy the bytes straight into its store without a String round-trip. This default
     * materialises both the key and the value to Strings and delegates to {@link #put(String, String, Object)} - the
     * String-keyed fallback, which is never on the gateway's hot update path.
     *
     * @param cacheId   the cache the update applies to.
     * @param keyView   a view over the item key bytes (valid only for the duration of the call).
     * @param valueView a view over the value bytes (valid only for the duration of the call), or {@code null}.
     */
    @SuppressWarnings("unchecked")
    default void putValueView(String cacheId, DirectBuffer keyView, DirectBuffer valueView) {
        put(cacheId, viewToString(keyView), (V) (valueView == null ? null : viewToString(valueView)));
    }

    /**
     * Apply a full-value (ADD_ITEM) update whose cacheId, key and value are all supplied as byte-views over the egress
     * frame, so a byte-keyed implementation copies the bytes straight into its stores with no String at all - the fully
     * zero-copy near-cache write used by the single-agent gateway. This default materialises the cacheId to a String
     * and delegates to {@link #putValueView(String, DirectBuffer, DirectBuffer)}, the String-keyed fallback.
     *
     * @param cacheIdView a view over the cacheId bytes (valid only for the duration of the call).
     * @param keyView     a view over the item key bytes (valid only for the duration of the call).
     * @param valueView   a view over the value bytes (valid only for the duration of the call), or {@code null}.
     */
    default void putValueView(DirectBuffer cacheIdView, DirectBuffer keyView, DirectBuffer valueView) {
        putValueView(viewToString(cacheIdView), keyView, valueView);
    }

    private static String viewToString(DirectBuffer view) {
        final int length = view.capacity();
        return length == 0 ? "" : view.getStringWithoutLengthUtf8(0, length);
    }
}
