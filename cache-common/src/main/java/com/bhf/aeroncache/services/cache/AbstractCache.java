package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;

import java.util.function.Supplier;

/**
 * Holds flyweights for returning results of actions.
 *
 * @param <I> The type on which the cache is indexed/keyed.
 * @param <K> The type of the key of entries in the cache.
 * @param <V> The type of the value of entries in the cache.
 */
public abstract class AbstractCache<I extends Reusable, K extends Reusable, V extends Reusable> implements Cache<I, K, V> {
    protected final AddCacheEntryResult<I, K> addCacheEntryResult;
    protected final RemoveCacheEntryResult<I, K> removeCacheEntryResult;
    protected final ClearCacheResult<I> clearCacheResult;
    protected final GetCacheEntryResult<I, K, V> getCacheEntryResult;
    protected final PatchValueResult<I, K, V> patchValueResult;
    protected final Supplier<I> indexSupplier;
    protected final Supplier<K> keySupplier;
    protected final Supplier<V> valueSupplier;
    protected final CacheStats<I> stats;

    /**
     * Monotonically increasing marker bumped on every content change. A cached hash is only reused while
     * the version it was computed at still matches this value.
     */
    protected long mutationVersion = 0L;
    private long cachedHashVersion = Long.MIN_VALUE;
    private long cachedHash = 0L;

    public AbstractCache(Supplier<I> indexSupplier, Supplier<K> keySupplier, Supplier<V> valueSupplier) {
        this.addCacheEntryResult = new AddCacheEntryResult<>(indexSupplier.get(), keySupplier.get());
        this.removeCacheEntryResult = new RemoveCacheEntryResult<>(indexSupplier.get(), keySupplier.get());
        this.clearCacheResult = new ClearCacheResult<>(indexSupplier.get());
        this.getCacheEntryResult = new GetCacheEntryResult<>(indexSupplier.get(), keySupplier.get(), valueSupplier.get());
        this.patchValueResult = new PatchValueResult<>(indexSupplier.get(), keySupplier.get(), valueSupplier.get());
        this.stats = new CacheStats<>(indexSupplier.get());
        this.indexSupplier = indexSupplier;
        this.keySupplier = keySupplier;
        this.valueSupplier = valueSupplier;
    }

    public void setCacheIdOnFlyweights(I cacheId) {
        addCacheEntryResult.getCacheId().copyFrom(cacheId);
        removeCacheEntryResult.getCacheId().copyFrom(cacheId);
        clearCacheResult.getCacheId().copyFrom(cacheId);
        getCacheEntryResult.getCacheId().copyFrom(cacheId);
        patchValueResult.getCacheId().copyFrom(cacheId);
    }

    @Override
    public CacheStats getCacheStats() {
        return stats;
    }

    @Override
    public void recordMutation() {
        mutationVersion++;
    }

    /**
     * The current mutation version of this cache; bumped on every content change.
     *
     * @return the mutation version.
     */
    public long getMutationVersion() {
        return mutationVersion;
    }

    @Override
    public final long getContentHash() {
        if (cachedHashVersion != mutationVersion) {
            cachedHash = computeContentHash();
            cachedHashVersion = mutationVersion;
        }
        return cachedHash;
    }

    /**
     * Compute the content hash from scratch over the current entries, in a deterministic (sorted-key)
     * order. Called by {@link #getContentHash()} only when the cached value is stale.
     *
     * @return the freshly computed content hash.
     */
    protected abstract long computeContentHash();
}
