package com.bhf.aeroncache.services.cache.impl;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.function.Consumer;

/**
 * A {@link CacheRequestConsumingPublisher} boundary that defers every request onto the cache client agent
 * thread via a {@link CacheClientExecutor}, rather than acting on the calling (web gateway worker) thread.
 * <p>
 * The delegate is the agent-side {@link ObservingCacheRequestPublisher}: because its observer registration now
 * runs inside the submitted command on the agent thread - the same thread that later resolves the observer
 * when the response is decoded - the observers (and the near cache they feed) can be single threaded. Callers
 * keep their existing pattern of registering a result {@link Consumer} and awaiting it; the consumer is simply
 * completed from the agent thread.
 */
@RequiredArgsConstructor
public class EnqueuingCacheRequestPublisher<RI extends Reusable, RK extends Reusable, RV extends Reusable, BI, BK, BV>
        implements CacheRequestConsumingPublisher<RI, RK, RV, BI, BK, BV> {

    private final CacheClientExecutor executor;
    private final CacheRequestConsumingPublisher<RI, RK, RV, BI, BK, BV> delegate;

    @Override
    public void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<RI>> consumer) {
        executor.submit(() -> delegate.sendCreateCache(requestId, cacheId, consumer));
    }

    @Override
    public void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<RI, RK>> c) {
        executor.submit(() -> delegate.addCacheEntry(requestId, cacheId, key, value, ttl, c));
    }

    @Override
    public void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<RI, RK, RV>> c) {
        executor.submit(() -> delegate.getCacheEntry(requestId, cacheId, key, c));
    }

    @Override
    public void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<RI>> consumer) {
        executor.submit(() -> delegate.deleteCache(requestId, cacheId, consumer));
    }

    @Override
    public void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<RI, RK>> c) {
        executor.submit(() -> delegate.removeCacheEntry(requestId, cacheId, key, c));
    }

    @Override
    public void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<RI, RK>> c) {
        executor.submit(() -> delegate.cancelItemRemoval(requestId, cacheId, key, c));
    }

    @Override
    public void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<RI, RK, RV>> c) {
        executor.submit(() -> delegate.patchValue(requestId, cacheId, key, value, c));
    }

    @Override
    public void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<RI>> c) {
        executor.submit(() -> delegate.clearCache(requestId, cacheId, c));
    }

    @Override
    public void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<RI, RK, RV>> c) {
        executor.submit(() -> delegate.getCacheEntries(requestId, cacheId, c));
    }

    @Override
    public void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<RI>> c) {
        executor.submit(() -> delegate.getCacheHash(requestId, cacheId, c));
    }

    @Override
    public void getAllCacheStats(String requestId, Consumer<CacheStatsResult<RI>> c) {
        executor.submit(() -> delegate.getAllCacheStats(requestId, c));
    }

    @Override
    public void getAllTimers(String requestId, Consumer<AllTimersResult<RI, RK>> c) {
        executor.submit(() -> delegate.getAllTimers(requestId, c));
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c) {
        executor.submit(() -> delegate.sendCacheSubscribe(requestId, cacheId, sendSnapshot, c));
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot, Consumer<CacheSubscriptionResult<RI, RK, RV>> c) {
        executor.submit(() -> delegate.sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, c));
    }

    @Override
    public void sendCacheUnsubscribe(String requestId, BI cacheId, Consumer<CacheUnsubscribeResult<RI>> c) {
        executor.submit(() -> delegate.sendCacheUnsubscribe(requestId, cacheId, c));
    }

    @Override
    public void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<RI, RK, RV>> consumer) {
        executor.submit(() -> delegate.sendBulkOperationsRequest(requestId, request, consumer));
    }

    @Override
    public void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<RI, RK>> c) {
        executor.submit(() -> delegate.incrementCounter(requestId, cacheId, key, amount, ttl, c));
    }

    @Override
    public void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<RI, RK>> c) {
        executor.submit(() -> delegate.decrementCounter(requestId, cacheId, key, amount, ttl, c));
    }

    @Override
    public void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<RI, RK>> c) {
        executor.submit(() -> delegate.setCounter(requestId, cacheId, key, value, ttl, c));
    }
}
