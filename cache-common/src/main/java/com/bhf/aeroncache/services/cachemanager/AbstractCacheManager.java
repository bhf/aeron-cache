package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;

import java.util.function.Supplier;

/**
 * Encapsulates flyweights for results of cache manager operations.
 *
 * @param <I> The type on which the individual caches are indexed.
 * @param <K> The type of the key of cache entries.
 * @param <V> The type of the value of cache entries.
 */
public abstract class AbstractCacheManager<I extends Reusable, K extends Reusable, V extends Reusable> implements CacheManager<I, K, V> {

    final CreateCacheResult<I> cacheCreationResult;
    final ClearCacheResult<I> clearCacheResult;
    final DeleteCacheResult<I> deleteCacheResult;
    final RemoveCacheEntryResult<I, K> removeCacheEntryResult;
    final PatchValueResult<I, K, V> patchValueResult;
    final GetCacheEntryResult<I, K, V> getCacheEntryResult;
    final GetAllCacheEntriesResult<I, K, V> getAllCacheEntriesResult;
    final GetCacheHashResult<I> getCacheHashResult;
    final CacheStatsResult<I> allCacheStatsResult;
    final Supplier<I> indexSupplier;
    final Supplier<K> keySupplier;
    final Supplier<V> valueSupplier;

    public AbstractCacheManager(Supplier<I> cacheIndexSupplier, Supplier<K> cacheKeySupplier, Supplier<V> cacheValueSupplier) {
        this.cacheCreationResult = new CreateCacheResult<>(cacheIndexSupplier.get());
        this.clearCacheResult = new ClearCacheResult<>(cacheIndexSupplier.get());
        this.deleteCacheResult = new DeleteCacheResult<>(cacheIndexSupplier.get());
        this.removeCacheEntryResult = new RemoveCacheEntryResult<>(cacheIndexSupplier.get(), cacheKeySupplier.get());
        this.patchValueResult = new PatchValueResult<>(cacheIndexSupplier.get(), cacheKeySupplier.get(), cacheValueSupplier.get());
        this.getCacheEntryResult = new GetCacheEntryResult<>(cacheIndexSupplier.get(), cacheKeySupplier.get(), cacheValueSupplier.get());
        this.getAllCacheEntriesResult = new GetAllCacheEntriesResult<>(cacheIndexSupplier.get());
        this.getCacheHashResult = new GetCacheHashResult<>(cacheIndexSupplier.get());
        this.allCacheStatsResult = new CacheStatsResult();
        this.indexSupplier = cacheIndexSupplier;
        this.keySupplier = cacheKeySupplier;
        this.valueSupplier = cacheValueSupplier;
    }

    @Override
    public GetCacheHashResult<I> getCacheHash(I cacheId) {
        getCacheHashResult.clear();
        getCacheHashResult.getCacheId().copyFrom(cacheId);
        var cache = getCache(cacheId);
        if (cache != null) {
            getCacheHashResult.setStatus(CacheOperationStatus.SUCCESS);
            getCacheHashResult.setHash(cache.getContentHash());
        } else {
            getCacheHashResult.setStatus(CacheOperationStatus.UNKNOWN_CACHE);
        }
        return getCacheHashResult;
    }

}
