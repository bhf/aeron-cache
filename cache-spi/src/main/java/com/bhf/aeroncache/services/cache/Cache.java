package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import io.aeron.ExclusivePublication;
import io.aeron.cluster.service.Cluster;
import org.agrona.DirectBuffer;

import java.util.Map;

public interface Cache<I extends Reusable, K extends Reusable, V extends Reusable> {

    /** Add an entry to the cache. */
    AddCacheEntryResult<I, K> add(K key, V value);

    /**
     * Add an entry, optionally producing an RFC 7386 JSON merge patch into {@code mergePatchOut} (null skips it).
     * If the key held a value, the patch has status {@code SUCCESS} with the delta as its value. On a first
     * insert it has status {@code UNKNOWN_KEY}: no delta, but the whole value should be sent as a baseline so a
     * patch subscriber that joined earlier is not left stale.
     */
    default AddCacheEntryResult<I, K> add(K key, V value, PatchValueResult<I, K, V> mergePatchOut) {
        return add(key, value);
    }

    /** Get an entry from the cache. */
    GetCacheEntryResult<I,K,V> get(K key);

    /** Remove an entry from the cache. */
    RemoveCacheEntryResult<I, K> remove(K key);

    /**
     * Patch the value of an existing entry. The current value and the supplied patch are both treated as JSON, and
     * the patch is merged into the current value.
     */
    PatchValueResult<I, K, V> patchValue(K key, V patch);

    /** Clear all entries from this cache. */
    ClearCacheResult<I> clearEntries();

    /** Get all the entries. */
    Map<K, V> getAllEntries();

    /** Get stats about this cache. */
    CacheStats<I> getCacheStats();

    /**
     * A content hash over every entry, computed in sorted-key order so it is comparable with a hash over the
     * same contents elsewhere (e.g. a near cache). Cached and only recomputed after a mutation.
     */
    long getContentHash();

    /**
     * Invalidate the cached {@link #getContentHash() hash}. Mutators call this themselves; it is exposed for
     * paths that change stored values in place, notably counter increment/decrement/set.
     */
    default void recordMutation() {
    }

    /** Take a snapshot of this cache. */
    void takeSnapshot(ExclusivePublication snapshotPublication, I cacheId, Cluster cluster);

    /** Apply the cache-level stats carried by a {@code CACHE_BEGIN} snapshot record. */
    int applyStats(DirectBuffer buffer, int offset);

    /** Load a single cache entry from a {@code CACHE_ENTRY} snapshot record into this cache. */
    int loadEntry(DirectBuffer buffer, int offset);

    /** Set the cache ID on all flyweight result objects used by this cache. */
    void setCacheIdOnFlyweights(I newCacheId);
}
