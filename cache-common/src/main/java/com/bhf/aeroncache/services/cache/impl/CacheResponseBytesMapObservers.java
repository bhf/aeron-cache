package com.bhf.aeroncache.services.cache.impl;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.collections.Object2ObjectHashMap;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Byte-keyed hot-path observer store for the single-agent Aeron gateway: correlates responses by probing with a
 * zero-copy view over the byte-backed requestId, so no String is decoded per response. Correct only when register
 * and resolve run on the same thread; the key/registration pooling and shared probe rely on that (the {@code
 * concurrent} mode allocates per call instead). Non-hot ops fall through to the String-keyed superclass.
 */
public class CacheResponseBytesMapObservers<I extends Reusable, K extends Reusable, V extends Reusable, BI, BK, BV>
        extends CacheResponseMapObservers<I, K, V, BI, BK, BV> {

    private static final class Registration {
        ReusableBytes key;
        Consumer<?> consumer;
    }

    private final Map<ReusableBytes, Registration> getCacheEntryByteObservers;
    private final Map<ReusableBytes, Registration> addCacheEntryByteObservers;
    private final Map<ReusableBytes, Registration> removeCacheEntryByteObservers;
    private final Map<ReusableBytes, Registration> patchValueByteObservers;
    private final Map<ReusableBytes, Registration> getCacheEntriesByteObservers;
    private final Map<ReusableBytes, Registration> getCacheHashByteObservers;
    private final Map<ReusableBytes, Registration> bulkOpsByteObservers;
    private final Map<ReusableBytes, Registration> incrementCounterByteObservers;
    private final Map<ReusableBytes, Registration> decrementCounterByteObservers;
    private final Map<ReusableBytes, Registration> setCounterByteObservers;
    private final Map<ReusableBytes, Registration> createCacheByteObservers;
    private final Map<ReusableBytes, Registration> clearCacheByteObservers;
    private final Map<ReusableBytes, Registration> deleteCacheByteObservers;
    private final Map<ReusableBytes, Registration> itemRemovalCancelledByteObservers;
    private final Map<ReusableBytes, Registration> allCacheStatsByteObservers;
    private final Map<ReusableBytes, Registration> allTimersByteObservers;

    private final boolean concurrent;
    private final ReusableBytes sharedProbe = new ReusableBytes();
    private final Deque<ReusableBytes> keyPool = new ArrayDeque<>();
    private final Deque<Registration> regPool = new ArrayDeque<>();

    public CacheResponseBytesMapObservers(boolean concurrent) {
        super(concurrent);
        this.concurrent = concurrent;
        getCacheEntryByteObservers = newMap(concurrent);
        addCacheEntryByteObservers = newMap(concurrent);
        removeCacheEntryByteObservers = newMap(concurrent);
        patchValueByteObservers = newMap(concurrent);
        getCacheEntriesByteObservers = newMap(concurrent);
        getCacheHashByteObservers = newMap(concurrent);
        bulkOpsByteObservers = newMap(concurrent);
        incrementCounterByteObservers = newMap(concurrent);
        decrementCounterByteObservers = newMap(concurrent);
        setCounterByteObservers = newMap(concurrent);
        createCacheByteObservers = newMap(concurrent);
        clearCacheByteObservers = newMap(concurrent);
        deleteCacheByteObservers = newMap(concurrent);
        itemRemovalCancelledByteObservers = newMap(concurrent);
        allCacheStatsByteObservers = newMap(concurrent);
        allTimersByteObservers = newMap(concurrent);
    }

    private static Map<ReusableBytes, Registration> newMap(boolean concurrent) {
        return concurrent ? new ConcurrentHashMap<>() : new Object2ObjectHashMap<>();
    }

    private void register(Map<ReusableBytes, Registration> map, String requestId, Consumer<?> c) {
        ReusableBytes key = acquireKey();
        key.copyFromUtf8(requestId);
        Registration reg = acquireRegistration();
        reg.key = key;
        reg.consumer = c;
        map.put(key, reg);
    }

    // Copies the requestId view's bytes into an owning (pooled) key so the registration outlives the inbound frame.
    private void registerView(Map<ReusableBytes, Registration> map, DirectBuffer requestId, Consumer<?> c) {
        ReusableBytes key = acquireKey();
        key.copyFrom(requestId, 0, requestId.capacity());
        Registration reg = acquireRegistration();
        reg.key = key;
        reg.consumer = c;
        map.put(key, reg);
    }

    private <T> void resolve(Map<ReusableBytes, Registration> map, RequestId rid, T result, boolean remove,
                             Consumer<T> singleConsumer) {
        Registration reg = remove ? map.remove(probe(rid)) : map.get(probe(rid));
        if (reg != null) {
            @SuppressWarnings("unchecked")
            Consumer<T> consumer = (Consumer<T>) reg.consumer;
            consumer.accept(result);
            if (remove) {
                releaseRegistration(reg);
            }
        }
        if (singleConsumer != null) {
            singleConsumer.accept(result);
        }
    }

    private ReusableBytes probe(RequestId rid) {
        ReusableBytes p = concurrent ? new ReusableBytes() : sharedProbe;
        if (rid.isByteBacked()) {
            p.wrap(rid.buffer(), rid.byteOffset(), rid.length());
        } else {
            // Cold path: a String-backed id still correlates, at the cost of encoding its bytes here.
            p.copyFromUtf8(rid.getRequestId());
        }
        return p;
    }

    private ReusableBytes acquireKey() {
        if (!concurrent) {
            ReusableBytes pooled = keyPool.pollLast();
            if (pooled != null) {
                pooled.clear();
                return pooled;
            }
        }
        return new ReusableBytes();
    }

    private Registration acquireRegistration() {
        if (!concurrent) {
            Registration pooled = regPool.pollLast();
            if (pooled != null) {
                return pooled;
            }
        }
        return new Registration();
    }

    private void releaseRegistration(Registration reg) {
        if (concurrent) {
            return;
        }
        keyPool.addLast(reg.key);
        reg.key = null;
        reg.consumer = null;
        regPool.addLast(reg);
    }

    @Override
    public void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<I>> c) {
        register(createCacheByteObservers, requestId, c);
    }

    @Override
    public void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<I>> c) {
        register(clearCacheByteObservers, requestId, c);
    }

    @Override
    public void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<I>> c) {
        register(deleteCacheByteObservers, requestId, c);
    }

    @Override
    public void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<I, K>> c) {
        register(itemRemovalCancelledByteObservers, requestId, c);
    }

    @Override
    public void getAllCacheStats(String requestId, Consumer<CacheStatsResult<I>> c) {
        register(allCacheStatsByteObservers, requestId, c);
    }

    @Override
    public void getAllTimers(String requestId, Consumer<AllTimersResult<I, K>> c) {
        register(allTimersByteObservers, requestId, c);
    }

    @Override
    public void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<I, K, V>> c) {
        register(getCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        register(addCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<I, K>> c) {
        register(removeCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<I, K, V>> c) {
        register(patchValueByteObservers, requestId, c);
    }

    @Override
    public void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<I, K, V>> c) {
        register(getCacheEntriesByteObservers, requestId, c);
    }

    @Override
    public void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<I>> c) {
        register(getCacheHashByteObservers, requestId, c);
    }

    @Override
    public void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<I, K, V>> c) {
        register(bulkOpsByteObservers, requestId, c);
    }

    @Override
    public void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<I, K>> c) {
        register(incrementCounterByteObservers, requestId, c);
    }

    @Override
    public void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<I, K>> c) {
        register(decrementCounterByteObservers, requestId, c);
    }

    @Override
    public void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<I, K>> c) {
        register(setCounterByteObservers, requestId, c);
    }

    @Override
    public void sendCreateCache(DirectBuffer requestId, Consumer<CreateCacheResult<I>> c) {
        registerView(createCacheByteObservers, requestId, c);
    }

    @Override
    public void clearCache(DirectBuffer requestId, Consumer<ClearCacheResult<I>> c) {
        registerView(clearCacheByteObservers, requestId, c);
    }

    @Override
    public void deleteCache(DirectBuffer requestId, Consumer<DeleteCacheResult<I>> c) {
        registerView(deleteCacheByteObservers, requestId, c);
    }

    @Override
    public void cancelItemRemoval(DirectBuffer requestId, Consumer<CancelItemRemovalResult<I, K>> c) {
        registerView(itemRemovalCancelledByteObservers, requestId, c);
    }

    @Override
    public void getAllCacheStats(DirectBuffer requestId, Consumer<CacheStatsResult<I>> c) {
        registerView(allCacheStatsByteObservers, requestId, c);
    }

    @Override
    public void getAllTimers(DirectBuffer requestId, Consumer<AllTimersResult<I, K>> c) {
        registerView(allTimersByteObservers, requestId, c);
    }

    @Override
    public void sendBulkOperationsRequest(DirectBuffer requestId, Consumer<BulkCacheOpsResult<I, K, V>> c) {
        registerView(bulkOpsByteObservers, requestId, c);
    }

    @Override
    public void getCacheEntry(DirectBuffer requestId, Consumer<GetCacheEntryResult<I, K, V>> c) {
        registerView(getCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void addCacheEntry(DirectBuffer requestId, Consumer<AddCacheEntryResult<I, K>> c) {
        registerView(addCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void removeCacheEntry(DirectBuffer requestId, Consumer<RemoveCacheEntryResult<I, K>> c) {
        registerView(removeCacheEntryByteObservers, requestId, c);
    }

    @Override
    public void patchValue(DirectBuffer requestId, Consumer<PatchValueResult<I, K, V>> c) {
        registerView(patchValueByteObservers, requestId, c);
    }

    @Override
    public void getCacheEntries(DirectBuffer requestId, Consumer<GetAllCacheEntriesResult<I, K, V>> c) {
        registerView(getCacheEntriesByteObservers, requestId, c);
    }

    @Override
    public void getCacheHash(DirectBuffer requestId, Consumer<GetCacheHashResult<I>> c) {
        registerView(getCacheHashByteObservers, requestId, c);
    }

    @Override
    public void incrementCounter(DirectBuffer requestId, Consumer<IncrementCounterResult<I, K>> c) {
        registerView(incrementCounterByteObservers, requestId, c);
    }

    @Override
    public void decrementCounter(DirectBuffer requestId, Consumer<DecrementCounterResult<I, K>> c) {
        registerView(decrementCounterByteObservers, requestId, c);
    }

    @Override
    public void setCounter(DirectBuffer requestId, Consumer<SetCounterResult<I, K>> c) {
        registerView(setCounterByteObservers, requestId, c);
    }

    @Override
    public void handleCacheCreated(CreateCacheResult<I> result) {
        resolve(createCacheByteObservers, result.requestId(), result, true, createCacheConsumer);
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> result) {
        resolve(clearCacheByteObservers, result.requestId(), result, true, clearCacheConsumer);
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> result) {
        resolve(deleteCacheByteObservers, result.requestId(), result, true, deleteCacheConsumer);
    }

    @Override
    public void handleItemRemovalCancelled(CancelItemRemovalResult<I, K> result) {
        resolve(itemRemovalCancelledByteObservers, result.requestId(), result, true, itemRemovalCancelledConsumer);
    }

    @Override
    public void handleAllCacheStats(CacheStatsResult<I> result) {
        resolve(allCacheStatsByteObservers, result.requestId(), result, true, null);
    }

    @Override
    public void handleAllTimers(AllTimersResult<I, K> result) {
        resolve(allTimersByteObservers, result.requestId(), result, result.isEndOfBatch(), null);
    }

    @Override
    public void handleCacheEntryResult(GetCacheEntryResult<I, K, V> result) {
        resolve(getCacheEntryByteObservers, result.requestId(), result, true, getCacheEntryConsumer);
    }

    @Override
    public void handleCacheEntryCreated(AddCacheEntryResult<I, K> result) {
        resolve(addCacheEntryByteObservers, result.requestId(), result, true, addCacheEntryConsumer);
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> result) {
        resolve(removeCacheEntryByteObservers, result.requestId(), result, true, removeCacheEntryConsumer);
    }

    @Override
    public void handleCacheEntryPatched(PatchValueResult<I, K, V> result) {
        resolve(patchValueByteObservers, result.requestId(), result, true, null);
    }

    @Override
    public void handleAllCacheEntries(GetAllCacheEntriesResult<I, K, V> result) {
        resolve(getCacheEntriesByteObservers, result.requestId(), result, result.isEndOfBatch(), getCacheEntriesConsumer);
    }

    @Override
    public void handleCacheHash(GetCacheHashResult<I> result) {
        resolve(getCacheHashByteObservers, result.requestId(), result, true, null);
    }

    @Override
    public void handleBulkOperationsResult(BulkCacheOpsResult<I, K, V> result) {
        resolve(bulkOpsByteObservers, result.requestId(), result, result.isEndOfBatch(), null);
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        resolve(incrementCounterByteObservers, result.requestId(), result, true, null);
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        resolve(decrementCounterByteObservers, result.requestId(), result, true, null);
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        resolve(setCounterByteObservers, result.requestId(), result, true, null);
    }
}
