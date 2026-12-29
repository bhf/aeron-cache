package com.bhf.aeroncache.near;

import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.StreamingHasher;

import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * A single near (local) cache.
 *
 * @param <K> the key type
 * @param <V> the value type
 */
public interface NearCache<K, V> {

    V get(K key);

    boolean containsKey(K key);

    void put(K key, V value);

    /**
     * Atomically compute a new value for a key. The remapping function is applied atomically with respect
     * to other mutations of the <em>same key</em> on this near cache, so a read-modify-write (such as
     * applying a merge patch onto the value already held) cannot interleave with a concurrent
     * {@link #put(Object, Object)} or another {@code compute} for that key and lose an update.
     *
     * @param key               the key to update.
     * @param remappingFunction given the key and the current value (or {@code null} if absent), returns the
     *                          new value to store, or {@code null} to remove the mapping.
     * @return the new value associated with the key, or {@code null} if the mapping was removed.
     */
    V compute(K key, BiFunction<K, V, V> remappingFunction);

    void remove(K key);

    void clear();

    /**
     * A snapshot of the current key/value pairs held locally.
     *
     * @return a copy of the local contents.
     */
    Map<K, V> snapshot();

    /**
     * Visit every entry in the form it is held, which for text may be a {@code TextValue} instead of a String. Entries
     * must not be modified, or kept beyond the visit if this cache is confined to one thread.
     */
    default void forEachHeld(BiConsumer<Object, Object> visitor) {
        snapshot().forEach(visitor);
    }

    /**
     * The value for a key in the form that {@link #forEachHeld} gave it, or for a {@code K}.
     *
     * @return the value as it is held, or {@link NearCacheManager#NEAR_CACHE_MISS} if the key isn't.
     */
    @SuppressWarnings("unchecked")
    default Object getHeld(Object key) {
        return containsKey((K) key) ? get((K) key) : NearCacheManager.NEAR_CACHE_MISS;
    }

    /**
     * Hash the local contents as the cluster hashes its own cache, so that the two are comparable.
     *
     * @param hasher the hasher to use, which is reset first.
     */
    @SuppressWarnings("unchecked")
    default long contentHash(StreamingHasher<String> hasher) {
        return ContentHashes.hashOf((Map<String, ?>) snapshot(), hasher);
    }

    /**
     * The number of items held locally.
     *
     * @return the item count.
     */
    int size();
}
