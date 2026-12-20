package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.Cache;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.cluster.service.Cluster;

/**
 * Top level cache manager interface.
 *
 * @param <I> The type the individual caches are indexed on.
 * @param <K> The type of the key of each individual cache.
 * @param <V> The type of the value of each individual cache.
 */
public interface CacheManager<I extends Reusable, K extends Reusable, V extends Reusable> {

    /** Create a cache. */
    CreateCacheResult<I> createCache(I cacheId);

    /** Get an existing cache. */
    Cache<I, K, V> getCache(I cacheId);

    /**
     * Take a snapshot of all caches being managed by this cache manager and serialize them to an {@link
     * ExclusivePublication}.
     */
    void takeSnapshot(ExclusivePublication snapshotPublication, Cluster cluster);

    /** Load all caches from a snapshot image. */
    void loadSnapshot(Image snapshotImage);

    /** Clear the requested cache of all entries. */
    ClearCacheResult<I> clearCache(I cacheId);

    /** Delete the requested cache. */
    DeleteCacheResult<I> deleteCache(I cacheId);

    /** Remove a specific cache entry. */
    RemoveCacheEntryResult<I, K> removeCacheEntry(I cacheId, K key);

    /**
     * Patch the value of a specific cache entry. The current value and the supplied patch are both treated as
     * JSON, and the patch is merged into the current value.
     */
    PatchValueResult<I, K, V> patchValue(I cacheId, K key, V patch);

    /** Get a specific cache entry. */
    GetCacheEntryResult<I, K, V> getCacheEntry(I cacheId, K key);

    /** Get all cache entries. */
    GetAllCacheEntriesResult<I, K, V> getAllCacheEntries(I cacheId);

    /** Get the content hash of a cache, recomputing it only if it has gone stale since it was last computed. */
    GetCacheHashResult<I> getCacheHash(I cacheId);

    /** Get stats from all caches. */
    CacheStatsResult<I> getCacheStatsResult();
}
