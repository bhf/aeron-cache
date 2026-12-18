package com.bhf.aeroncache.services.cache.impl;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.ConsumingResponseHandler;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Use multiple per-request {@link Map} instances to store one-shot {@link Consumer} callbacks.
 * See the JMH test: CacheResponseMapObserversJMH vs CacheResponseObserversJMH - illustrates
 * that copy on write activity becomes dominant under heavy write loads due to the nature of
 * one shot request-response vs. "initialized once long-lived observers".
 * <p>
 * By default the maps are {@link ConcurrentHashMap}s, since the observing publisher registers on web gateway
 * worker threads while the agent resolves. When the queued cache client agent owns both registration and
 * resolution on its single thread, a plain {@link HashMap} variant is used instead (see the {@code concurrent}
 * constructor), dropping the concurrency overhead.
 */
@Getter
@Setter
@Log4j2
public class CacheResponseMapObservers<I extends Reusable, K extends Reusable, V extends Reusable, BI, BK, BV> implements ConsumingResponseHandler<I,K,V, BI, BK, BV> {

    final Map<String, Consumer<CreateCacheResult<I>>> createCacheObservers;
    final Map<String, Consumer<AddCacheEntryResult<I, K>>> addCacheEntryObservers;
    final Map<String, Consumer<GetCacheEntryResult<I, K, V>>> getCacheEntryObservers;
    final Map<String, Consumer<DeleteCacheResult<I>>> deleteCacheObservers;
    final Map<String, Consumer<RemoveCacheEntryResult<I, K>>> removeCacheEntryObservers;
    final Map<String, Consumer<CancelItemRemovalResult<I, K>>> itemRemovalCancelledObservers;
    final Map<String, Consumer<PatchValueResult<I, K, V>>> patchValueObservers;
    final Map<String, Consumer<ClearCacheResult<I>>> clearCacheObservers;
    final Map<String, Consumer<GetAllCacheEntriesResult<I, K, V>>> getCacheEntriesObservers;
    final Map<String, Consumer<GetCacheHashResult<I>>> getCacheHashObservers;
    final Map<String, Consumer<CacheStatsResult<I>>> allCacheStatsObservers;
    final Map<String, Consumer<AllTimersResult<I, K>>> allTimersObservers;
    final Map<String, Consumer<CacheSubscriptionResult<I,K,V>>> cacheSubscribeObservers;
    final Map<String, Consumer<CacheUnsubscribeResult<I>>> cacheUnsubscribeObservers;
    final Map<String, Consumer<BulkCacheOpsResult<I,K,V>>> bulkOpsObservers;
    final Map<String, Consumer<IncrementCounterResult<I, K>>> incrementCounterObservers;
    final Map<String, Consumer<DecrementCounterResult<I, K>>> decrementCounterObservers;
    final Map<String, Consumer<SetCounterResult<I, K>>> setCounterObservers;

    Consumer<CreateCacheResult<I>> createCacheConsumer;
    Consumer<AddCacheEntryResult<I, K>> addCacheEntryConsumer;
    Consumer<ClearCacheResult<I>> clearCacheConsumer;
    Consumer<DeleteCacheResult<I>> deleteCacheConsumer;
    Consumer<RemoveCacheEntryResult<I, K>> removeCacheEntryConsumer;
    Consumer<CancelItemRemovalResult<I, K>> itemRemovalCancelledConsumer;
    Consumer<GetCacheEntryResult<I, K, V>> getCacheEntryConsumer;
    Consumer<GetAllCacheEntriesResult<I, K, V>> getCacheEntriesConsumer;

    /**
     * Create observers backed by {@link ConcurrentHashMap}s, for the request path where registration and
     * resolution happen on different threads.
     */
    public CacheResponseMapObservers() {
        this(true);
    }

    /**
     * @param concurrent {@code true} to back the observer maps with {@link ConcurrentHashMap} (registration and
     *                   resolution on different threads); {@code false} to use plain {@link HashMap}s, valid only
     *                   when a single thread (the queued cache client agent) owns both.
     */
    public CacheResponseMapObservers(boolean concurrent) {
        createCacheObservers = newMap(concurrent);
        addCacheEntryObservers = newMap(concurrent);
        getCacheEntryObservers = newMap(concurrent);
        deleteCacheObservers = newMap(concurrent);
        removeCacheEntryObservers = newMap(concurrent);
        itemRemovalCancelledObservers = newMap(concurrent);
        patchValueObservers = newMap(concurrent);
        clearCacheObservers = newMap(concurrent);
        getCacheEntriesObservers = newMap(concurrent);
        getCacheHashObservers = newMap(concurrent);
        allCacheStatsObservers = newMap(concurrent);
        allTimersObservers = newMap(concurrent);
        cacheSubscribeObservers = newMap(concurrent);
        cacheUnsubscribeObservers = newMap(concurrent);
        bulkOpsObservers = newMap(concurrent);
        incrementCounterObservers = newMap(concurrent);
        decrementCounterObservers = newMap(concurrent);
        setCounterObservers = newMap(concurrent);
    }

    private static <K2, V2> Map<K2, V2> newMap(boolean concurrent) {
        return concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
    }

    @Override
    public void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<I>> consumer) {
        createCacheObservers.put(requestId, consumer);
    }

    @Override
    public void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        addCacheEntryObservers.put(requestId, c);
    }

    @Override
    public void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<I, K, V>> c) {
        getCacheEntryObservers.put(requestId, c);
    }

    @Override
    public void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<I>> consumer) {
        deleteCacheObservers.put(requestId, consumer);
    }

    @Override
    public void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<I, K>> c) {
        removeCacheEntryObservers.put(requestId, c);
    }

    @Override
    public void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<I, K>> c) {
        itemRemovalCancelledObservers.put(requestId, c);
    }

    @Override
    public void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<I, K, V>> c) {
        patchValueObservers.put(requestId, c);
    }

    @Override
    public void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<I>> c) {
        clearCacheObservers.put(requestId, c);
    }

    @Override
    public void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<I, K, V>> c) {
        getCacheEntriesObservers.put(requestId, c);
    }

    @Override
    public void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<I>> c) {
        getCacheHashObservers.put(requestId, c);
    }

    @Override
    public void getAllCacheStats(String requestId, Consumer<CacheStatsResult<I>> c) {
        allCacheStatsObservers.put(requestId, c);
    }

    @Override
    public void getAllTimers(String requestId, Consumer<AllTimersResult<I, K>> c) {
        allTimersObservers.put(requestId, c);
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot, Consumer<CacheSubscriptionResult<I,K,V>> c) {
        cacheSubscribeObservers.put(requestId, c);
    }

    @Override
    public void sendCacheUnsubscribe(String requestId, BI cacheId, Consumer<CacheUnsubscribeResult<I>> c) {
        cacheUnsubscribeObservers.put(requestId, c);
    }

    @Override
    public void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<I,K,V>> c) {
        bulkOpsObservers.put(requestId, c);
    }

    @Override
    public void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<I, K>> c) {
        incrementCounterObservers.put(requestId, c);
    }

    @Override
    public void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<I, K>> c) {
        decrementCounterObservers.put(requestId, c);
    }

    @Override
    public void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<I, K>> c) {
        setCounterObservers.put(requestId, c);
    }

    @Override
    public void handleCacheEntryResult(GetCacheEntryResult<I, K, V> getCacheEntryResult) {
        var targetId = getCacheEntryResult.getRequestId();
        var observer = getCacheEntryObservers.remove(targetId);
        if (observer != null) {
            observer.accept(getCacheEntryResult);
        }

        if (getCacheEntryConsumer != null) {
            getCacheEntryConsumer.accept(getCacheEntryResult);
        }
    }

    @Override
    public void handleAllCacheEntries(GetAllCacheEntriesResult<I, K, V> getCacheEntriesResult) {
        var targetId = getCacheEntriesResult.getRequestId();
        var observer = getCacheEntriesResult.isEndOfBatch() ? getCacheEntriesObservers.remove(targetId) :
                getCacheEntriesObservers.get(targetId);
        if (observer != null) {
            observer.accept(getCacheEntriesResult);
        }

        if (getCacheEntriesConsumer != null) {
            getCacheEntriesConsumer.accept(getCacheEntriesResult);
        }
    }

    @Override
    public void handleCacheHash(GetCacheHashResult<I> getCacheHashResult) {
        var targetId = getCacheHashResult.getRequestId();
        var observer = getCacheHashObservers.remove(targetId);
        if (observer != null) {
            observer.accept(getCacheHashResult);
        }
    }

    @Override
    public void handleCacheCreated(CreateCacheResult<I> createCacheResult) {
        var targetId = createCacheResult.getRequestId();
        var observer = createCacheObservers.remove(targetId);
        if (observer != null) {
            observer.accept(createCacheResult);
        }

        if (createCacheConsumer != null) {
            createCacheConsumer.accept(createCacheResult);
        }
    }

    @Override
    public void handleCacheEntryCreated(AddCacheEntryResult<I, K> addCacheEntryResult) {
        var targetId = addCacheEntryResult.getRequestId();
        var observer = addCacheEntryObservers.remove(targetId);
        if (observer != null) {
            observer.accept(addCacheEntryResult);
        }

        if (addCacheEntryConsumer != null) {
            addCacheEntryConsumer.accept(addCacheEntryResult);
        }
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult) {
        var targetId = removeCacheEntryResult.getRequestId();
        var observer = removeCacheEntryObservers.remove(targetId);
        if (observer != null) {
            observer.accept(removeCacheEntryResult);
        }

        if (removeCacheEntryConsumer != null) {
            removeCacheEntryConsumer.accept(removeCacheEntryResult);
        }
    }

    @Override
    public void handleItemRemovalCancelled(CancelItemRemovalResult<I, K> cancelItemRemovalResult) {
        var targetId = cancelItemRemovalResult.getRequestId();
        var observer = itemRemovalCancelledObservers.remove(targetId);
        if (observer != null) {
            observer.accept(cancelItemRemovalResult);
        }

        if (itemRemovalCancelledConsumer != null) {
            itemRemovalCancelledConsumer.accept(cancelItemRemovalResult);
        }
    }

    @Override
    public void handleCacheEntryPatched(PatchValueResult<I, K, V> patchValueResult) {
        var targetId = patchValueResult.getRequestId();
        var observer = patchValueObservers.remove(targetId);
        if (observer != null) {
            observer.accept(patchValueResult);
        }
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> clearCacheResult) {
        var targetId = clearCacheResult.getRequestId();
        var observer = clearCacheObservers.remove(targetId);
        if (observer != null) {
            observer.accept(clearCacheResult);
        }

        if (clearCacheConsumer != null) {
            clearCacheConsumer.accept(clearCacheResult);
        }
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> deleteCacheResult) {
        var targetId = deleteCacheResult.getRequestId();
        var observer = deleteCacheObservers.remove(targetId);
        if (observer != null) {
            observer.accept(deleteCacheResult);
        }

        if (deleteCacheConsumer != null) {
            deleteCacheConsumer.accept(deleteCacheResult);
        }
    }

    @Override
    public void handleAllCacheStats(CacheStatsResult<I> cacheStatsResult) {
        var targetId = cacheStatsResult.getRequestId();
        var observer = allCacheStatsObservers.remove(targetId);
        if (observer != null) {
            observer.accept(cacheStatsResult);
        }
    }

    @Override
    public void handleAllTimers(AllTimersResult<I, K> allTimersResult) {
        var targetId = allTimersResult.getRequestId();
        var observer = allTimersResult.isEndOfBatch() ? allTimersObservers.remove(targetId) :
                allTimersObservers.get(targetId);
        if (observer != null) {
            observer.accept(allTimersResult);
        }
    }

    @Override
    public void handleCacheSubscribeResponse(CacheSubscriptionResult<I,K,V> cacheSubscriptionResult) {
        var targetId = cacheSubscriptionResult.getRequestId();
        log.info("Got cache subscribe response on requestId {}", targetId);
        var observer = cacheSubscriptionResult.isEob() ? cacheSubscribeObservers.remove(targetId) :
                cacheSubscribeObservers.get(targetId);
        if (observer != null) {
            observer.accept(cacheSubscriptionResult);
        }
    }

    @Override
    public void handleCacheUnsubscribeResponse(CacheUnsubscribeResult<I> cacheUnsubscribeResult) {
        var targetId = cacheUnsubscribeResult.getRequestId();
        log.info("Got cache unsubscribe response on requestId {}", targetId);
        var observer = cacheUnsubscribeObservers.remove(targetId);
        if (observer != null) {
            observer.accept(cacheUnsubscribeResult);
        }
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> cacheEntryUpdateResult) {

    }

    @Override
    public void handleBulkOperationsResult(BulkCacheOpsResult<I, K, V> bulkCacheOpsResult) {
        var targetId = bulkCacheOpsResult.getRequestId();
        log.info("Got bulk ops response on requestId {}", targetId);
        var observer = bulkCacheOpsResult.isEndOfBatch() ? bulkOpsObservers.remove(targetId) :
                bulkOpsObservers.get(targetId);
        if (observer != null) {
            observer.accept(bulkCacheOpsResult);
        }
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        var targetId = result.getRequestId();
        log.info("Got counter increment response on requestId {}", targetId);
        var observer = incrementCounterObservers.remove(targetId);
        if (observer != null) {
            observer.accept(result);
        }
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        var targetId = result.getRequestId();
        log.info("Got counter decrement response on requestId {}", targetId);
        var observer = decrementCounterObservers.remove(targetId);
        if (observer != null) {
            observer.accept(result);
        }
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        var targetId = result.getRequestId();
        log.info("Got counter set response on requestId {}", targetId);
        var observer = setCounterObservers.remove(targetId);
        if (observer != null) {
            observer.accept(result);
        }
    }
}