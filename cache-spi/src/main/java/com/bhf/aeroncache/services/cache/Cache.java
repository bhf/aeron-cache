package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import io.aeron.ExclusivePublication;
import io.aeron.cluster.service.Cluster;
import org.agrona.DirectBuffer;

import java.util.Map;

public interface Cache<I extends Reusable, K extends Reusable, V extends Reusable> {

    /**
     * Add an entry to the cache.
     *
     * @param key   The key of the entry to add.
     * @param value The value of the entry to add.
     * @return The result of adding the entry.
     */
    AddCacheEntryResult<I, K> add(K key, V value);

    /**
     * Add an entry to the cache, optionally producing a JSON merge patch (RFC 7386)
     * describing the change from any pre-existing value to the new value.
     *
     * <p>When {@code mergePatchOut} is non-null and the key already held a value,
     * the implementation populates {@code mergePatchOut} with the merge patch
     * (status {@link com.bhf.aeroncache.models.results.CacheOperationStatus#SUCCESS}
     * and the patch document as the entry value). When there was no previous value
     * (a first insert), {@code mergePatchOut} carries status
     * {@link com.bhf.aeroncache.models.results.CacheOperationStatus#UNKNOWN_KEY} to signal that there is no
     * delta but the whole value should still be sent as an initial baseline, so a patch subscriber that
     * joined before the key existed is not left with a stale (empty) view. When {@code mergePatchOut} is
     * null, no patch is produced.
     *
     * @param key           The key of the entry to add.
     * @param value         The value of the entry to add.
     * @param mergePatchOut An out-parameter flyweight populated with the merge patch,
     *                      or {@code null} to skip merge patch production.
     * @return The result of adding the entry.
     */
    default AddCacheEntryResult<I, K> add(K key, V value, PatchValueResult<I, K, V> mergePatchOut) {
        return add(key, value);
    }

    /**
     * Get an entry from the cache.
     * @param key The key of the entry to get.
     * @return The result of the get operation.
     */
    GetCacheEntryResult<I,K,V> get(K key);

    /**
     * Remove an entry from the cache.
     *
     * @param key The key of the entry to remove.
     * @return The removed entry.
     */
    RemoveCacheEntryResult<I, K> remove(K key);

    /**
     * Patch the value of an existing entry. The current value and the supplied
     * patch are both treated as JSON, and the patch is merged into the current
     * value.
     *
     * @param key   The key of the entry to patch.
     * @param patch The JSON patch to merge into the current value.
     * @return The result of patching the value, including a reference to the updated value.
     */
    PatchValueResult<I, K, V> patchValue(K key, V patch);

    /**
     * Clear all entries from this cache.
     *
     * @return The result of clearing all entries.
     */
    ClearCacheResult<I> clearEntries();

    /**
     * Get all the entries.
     * @return A {@link Map} of all entries in this cache.
     */
    Map<K, V> getAllEntries();

    /**
     * Get stats about this cache.
     * @return A {@link CacheStats} reusable.
     */
    CacheStats<I> getCacheStats();

    /**
     * A content hash over every entry in this cache, computed in a deterministic (sorted-key) order so
     * that it is reproducible and directly comparable with a hash computed over the same contents
     * elsewhere (for example a near cache holding the same entries).
     *
     * <p>The hash is cached and only recomputed when the cache's content has changed since it was last
     * calculated (see {@link #recordMutation()}), so repeated calls with no intervening mutation return
     * the cached value without re-hashing.
     *
     * @return the content hash of this cache.
     */
    long getContentHash();

    /**
     * Record that this cache's content has changed, invalidating any cached {@link #getContentHash() hash}.
     *
     * <p>Mutating operations on this cache call this for themselves. It is exposed for paths that change
     * stored values <em>in place</em> without going through this cache's own mutators - notably counter
     * increment/decrement/set, which mutate the stored value directly.
     */
    default void recordMutation() {
    }

    /**
     * Take a snapshot of this cache.
     *
     * @param snapshotPublication
     * @param cacheId
     * @param cluster
     */
    void takeSnapshot(ExclusivePublication snapshotPublication, I cacheId, Cluster cluster);

    /**
     * Apply the cache-level stats carried by a {@code CACHE_BEGIN} snapshot record.
     *
     * @param buffer to read from.
     * @param offset at which the stats begin.
     * @return the next offset to read from.
     */
    int applyStats(DirectBuffer buffer, int offset);

    /**
     * Load a single cache entry from a {@code CACHE_ENTRY} snapshot record into this cache.
     *
     * @param buffer to read from.
     * @param offset at which the entry begins.
     * @return the next offset to read from.
     */
    int loadEntry(DirectBuffer buffer, int offset);

    /**
     * Set the cache ID on all flyweight result objects used by this cache.
     * @param newCacheId
     */
    void setCacheIdOnFlyweights(I newCacheId);
}
