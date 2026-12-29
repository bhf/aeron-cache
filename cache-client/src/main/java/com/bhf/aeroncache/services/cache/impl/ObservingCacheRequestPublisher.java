package com.bhf.aeroncache.services.cache.impl;

import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.CacheResponseHandler;
import com.bhf.aeroncache.services.cache.ConsumingResponseHandler;
import com.bhf.aeroncache.types.ReusableString;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;

import java.util.List;
import java.util.function.Consumer;

/**
 * A simple observer that delegates methods which don't pass in a {@link Consumer}.
 * <p>
 * The observer store is injectable: by default a {@link CacheResponseMapObservers} backed by concurrent maps
 * (registration and resolution happen on different threads), but the queued cache client agent passes a plain
 * (non-concurrent) store, since it owns both registration and resolution on its single thread.
 */
@Log4j2
public class ObservingCacheRequestPublisher<I extends Reusable, K extends Reusable, V extends Reusable, BI, BK, BV> implements CacheRequestPublisher<BI, BK, BV>, CacheRequestConsumingPublisher<I,K,V, BI, BK, BV>, CacheResponseHandler<I,K,V> {

    private final CacheRequestPublisher<BI, BK, BV> rbPublisher;
    private final ConsumingResponseHandler<I,K,V, BI, BK, BV> cacheResponseObservers;
    private final CacheResponseCallbackHandler<I,K,V> cacheResponseHandler;

    public ObservingCacheRequestPublisher(CacheRequestPublisher<BI, BK, BV> rbPublisher) {
        this(rbPublisher, new CacheResponseMapObservers<>());
    }

    public ObservingCacheRequestPublisher(CacheRequestPublisher<BI, BK, BV> rbPublisher,
                                          ConsumingResponseHandler<I, K, V, BI, BK, BV> cacheResponseObservers) {
        this.rbPublisher = rbPublisher;
        this.cacheResponseObservers = cacheResponseObservers;
        this.cacheResponseHandler = new CacheResponseCallbackHandler<>(cacheResponseObservers);
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onCreateCache(Consumer<CreateCacheResult<I>> c) {
        cacheResponseObservers.setCreateCacheConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onAddCacheEntry(Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.setAddCacheEntryConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onClearCache(Consumer<ClearCacheResult<I>> c) {
        cacheResponseObservers.setClearCacheConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onDeleteCache(Consumer<DeleteCacheResult<I>> c) {
        cacheResponseObservers.setDeleteCacheConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onRemoveCacheEntry(Consumer<RemoveCacheEntryResult<I, K>> c) {
        cacheResponseObservers.setRemoveCacheEntryConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onItemRemovalCancelled(Consumer<CancelItemRemovalResult<I, K>> c) {
        cacheResponseObservers.setItemRemovalCancelledConsumer(c);
        return this;
    }

    public ObservingCacheRequestPublisher<I,K,V, BI, BK, BV> onGetCacheEntry(Consumer<GetCacheEntryResult<I, K, V>> c) {
        cacheResponseObservers.setGetCacheEntryConsumer(c);
        return this;
    }

    @Override
    public void sendCreateCache(String requestId, BI cacheId) {
        rbPublisher.sendCreateCache(requestId, cacheId);
    }

    @Override
    public void sendCreateCache(String requestId, BI cacheId, Consumer<CreateCacheResult<I>> consumer) {
        cacheResponseObservers.sendCreateCache(requestId, cacheId, consumer);
        rbPublisher.sendCreateCache(requestId, cacheId);
    }


    @Override
    public void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl) {
        rbPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    @Override
    public void addCacheEntry(String requestId, BI cacheId, BK key, BV value, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.addCacheEntry(requestId, cacheId, key, value, ttl, c);
        rbPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    @Override
    public void getCacheEntry(String requestId, BI cacheId, BK key) {
        rbPublisher.getCacheEntry(requestId, cacheId, key);
    }

    @Override
    public void getCacheEntry(String requestId, BI cacheId, BK key, Consumer<GetCacheEntryResult<I, K, V>> c) {
        cacheResponseObservers.getCacheEntry(requestId, cacheId, key, c);
        rbPublisher.getCacheEntry(requestId, cacheId, key);
    }

    @Override
    public void clearCache(String requestId, BI cacheId) {
        rbPublisher.clearCache(requestId, cacheId);
    }

    @Override
    public void clearCache(String requestId, BI cacheId, Consumer<ClearCacheResult<I>> c) {
        cacheResponseObservers.clearCache(requestId, cacheId, c);
        rbPublisher.clearCache(requestId, cacheId);
    }

    @Override
    public void deleteCache(String requestId, BI cacheId) {
        rbPublisher.deleteCache(requestId, cacheId);
    }

    @Override
    public void deleteCache(String requestId, BI cacheId, Consumer<DeleteCacheResult<I>> consumer) {
        cacheResponseObservers.deleteCache(requestId, cacheId, consumer);
        rbPublisher.deleteCache(requestId, cacheId);
    }

    @Override
    public void removeCacheEntry(String requestId, BI cacheId, BK key) {
        rbPublisher.removeCacheEntry(requestId, cacheId, key);
    }

    @Override
    public void removeCacheEntry(String requestId, BI cacheId, BK key, Consumer<RemoveCacheEntryResult<I, K>> c) {
        cacheResponseObservers.removeCacheEntry(requestId, cacheId, key, c);
        rbPublisher.removeCacheEntry(requestId, cacheId, key);
    }

    @Override
    public void cancelItemRemoval(String requestId, BI cacheId, BK key) {
        rbPublisher.cancelItemRemoval(requestId, cacheId, key);
    }

    @Override
    public void cancelItemRemoval(String requestId, BI cacheId, BK key, Consumer<CancelItemRemovalResult<I, K>> c) {
        cacheResponseObservers.cancelItemRemoval(requestId, cacheId, key, c);
        rbPublisher.cancelItemRemoval(requestId, cacheId, key);
    }

    @Override
    public void patchValue(String requestId, BI cacheId, BK key, BV value) {
        rbPublisher.patchValue(requestId, cacheId, key, value);
    }

    @Override
    public void patchValue(String requestId, BI cacheId, BK key, BV value, Consumer<PatchValueResult<I, K, V>> c) {
        cacheResponseObservers.patchValue(requestId, cacheId, key, value, c);
        rbPublisher.patchValue(requestId, cacheId, key, value);
    }

    // Zero-copy forward overloads: register by String requestId, forward cacheId/key/value as DirectBuffer views.

    public void sendCreateCache(String requestId, DirectBuffer cacheId, Consumer<CreateCacheResult<I>> consumer) {
        cacheResponseObservers.sendCreateCache(requestId, null, consumer);
        rbPublisher.sendCreateCache(requestId, cacheId);
    }

    public void addCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.addCacheEntry(requestId, null, null, null, ttl, c);
        rbPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    public void patchValue(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, Consumer<PatchValueResult<I, K, V>> c) {
        cacheResponseObservers.patchValue(requestId, null, null, null, c);
        rbPublisher.patchValue(requestId, cacheId, key, value);
    }

    public void removeCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, Consumer<RemoveCacheEntryResult<I, K>> c) {
        cacheResponseObservers.removeCacheEntry(requestId, null, null, c);
        rbPublisher.removeCacheEntry(requestId, cacheId, key);
    }

    public void cancelItemRemoval(String requestId, DirectBuffer cacheId, DirectBuffer key, Consumer<CancelItemRemovalResult<I, K>> c) {
        cacheResponseObservers.cancelItemRemoval(requestId, null, null, c);
        rbPublisher.cancelItemRemoval(requestId, cacheId, key);
    }

    public void clearCache(String requestId, DirectBuffer cacheId, Consumer<ClearCacheResult<I>> c) {
        cacheResponseObservers.clearCache(requestId, null, c);
        rbPublisher.clearCache(requestId, cacheId);
    }

    public void deleteCache(String requestId, DirectBuffer cacheId, Consumer<DeleteCacheResult<I>> consumer) {
        cacheResponseObservers.deleteCache(requestId, null, consumer);
        rbPublisher.deleteCache(requestId, cacheId);
    }

    public void addCounterEntry(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.addCacheEntry(requestId, null, null, null, ttl, c);
        rbPublisher.addCounterEntry(requestId, cacheId, counterId, initialValue, ttl);
    }

    public void incrementCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, Consumer<IncrementCounterResult<I, K>> c) {
        cacheResponseObservers.incrementCounter(requestId, null, null, amount, ttl, c);
        rbPublisher.incrementCounter(requestId, cacheId, counterId, amount, ttl);
    }

    public void decrementCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, Consumer<DecrementCounterResult<I, K>> c) {
        cacheResponseObservers.decrementCounter(requestId, null, null, amount, ttl, c);
        rbPublisher.decrementCounter(requestId, cacheId, counterId, amount, ttl);
    }

    public void setCounter(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long value, long ttl, Consumer<SetCounterResult<I, K>> c) {
        cacheResponseObservers.setCounter(requestId, null, null, value, ttl, c);
        rbPublisher.setCounter(requestId, cacheId, counterId, value, ttl);
    }

    // Full zero-copy overloads: requestId is a DirectBuffer view too. Only valid against a byte-keyed observer store.

    public void sendCreateCache(DirectBuffer requestId, DirectBuffer cacheId, Consumer<CreateCacheResult<I>> c) {
        cacheResponseObservers.sendCreateCache(requestId, c);
        rbPublisher.sendCreateCache(requestId, cacheId);
    }

    public void clearCache(DirectBuffer requestId, DirectBuffer cacheId, Consumer<ClearCacheResult<I>> c) {
        cacheResponseObservers.clearCache(requestId, c);
        rbPublisher.clearCache(requestId, cacheId);
    }

    public void deleteCache(DirectBuffer requestId, DirectBuffer cacheId, Consumer<DeleteCacheResult<I>> c) {
        cacheResponseObservers.deleteCache(requestId, c);
        rbPublisher.deleteCache(requestId, cacheId);
    }

    public void cancelItemRemoval(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, Consumer<CancelItemRemovalResult<I, K>> c) {
        cacheResponseObservers.cancelItemRemoval(requestId, c);
        rbPublisher.cancelItemRemoval(requestId, cacheId, key);
    }

    public void getAllCacheStats(DirectBuffer requestId, Consumer<CacheStatsResult<I>> c) {
        cacheResponseObservers.getAllCacheStats(requestId, c);
        rbPublisher.getAllCacheStats(requestId);
    }

    public void getAllTimers(DirectBuffer requestId, Consumer<AllTimersResult<I, K>> c) {
        cacheResponseObservers.getAllTimers(requestId, c);
        rbPublisher.getAllTimers(requestId);
    }

    public void sendBulkOperationsRequest(DirectBuffer requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<I, K, V>> c) {
        cacheResponseObservers.sendBulkOperationsRequest(requestId, c);
        rbPublisher.sendBulkOperationsRequest(requestId, request);
    }

    public void addCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.addCacheEntry(requestId, c);
        rbPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    public void patchValue(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, Consumer<PatchValueResult<I, K, V>> c) {
        cacheResponseObservers.patchValue(requestId, c);
        rbPublisher.patchValue(requestId, cacheId, key, value);
    }

    public void removeCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, Consumer<RemoveCacheEntryResult<I, K>> c) {
        cacheResponseObservers.removeCacheEntry(requestId, c);
        rbPublisher.removeCacheEntry(requestId, cacheId, key);
    }

    public void getCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, Consumer<GetCacheEntryResult<I, K, V>> c) {
        cacheResponseObservers.getCacheEntry(requestId, c);
        rbPublisher.getCacheEntry(requestId, cacheId, key);
    }

    public void getCacheEntries(DirectBuffer requestId, DirectBuffer cacheId, Consumer<GetAllCacheEntriesResult<I, K, V>> c) {
        cacheResponseObservers.getCacheEntries(requestId, c);
        rbPublisher.getCacheEntries(requestId, cacheId);
    }

    public void getCacheHash(DirectBuffer requestId, DirectBuffer cacheId, Consumer<GetCacheHashResult<I>> c) {
        cacheResponseObservers.getCacheHash(requestId, c);
        rbPublisher.getCacheHash(requestId, cacheId);
    }

    public void addCounterEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl, Consumer<AddCacheEntryResult<I, K>> c) {
        cacheResponseObservers.addCacheEntry(requestId, c);
        rbPublisher.addCounterEntry(requestId, cacheId, counterId, initialValue, ttl);
    }

    public void incrementCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, Consumer<IncrementCounterResult<I, K>> c) {
        cacheResponseObservers.incrementCounter(requestId, c);
        rbPublisher.incrementCounter(requestId, cacheId, counterId, amount, ttl);
    }

    public void decrementCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, Consumer<DecrementCounterResult<I, K>> c) {
        cacheResponseObservers.decrementCounter(requestId, c);
        rbPublisher.decrementCounter(requestId, cacheId, counterId, amount, ttl);
    }

    public void setCounter(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long value, long ttl, Consumer<SetCounterResult<I, K>> c) {
        cacheResponseObservers.setCounter(requestId, c);
        rbPublisher.setCounter(requestId, cacheId, counterId, value, ttl);
    }

    @Override
    public void getCacheEntries(String requestId, BI cacheId) {
        rbPublisher.getCacheEntries(requestId, cacheId);
    }

    @Override
    public void getCacheEntries(String requestId, BI cacheId, Consumer<GetAllCacheEntriesResult<I, K, V>> c) {
        cacheResponseObservers.getCacheEntries(requestId, cacheId, c);
        rbPublisher.getCacheEntries(requestId, cacheId);
    }

    @Override
    public void getCacheHash(String requestId, BI cacheId) {
        rbPublisher.getCacheHash(requestId, cacheId);
    }

    @Override
    public void getCacheHash(String requestId, BI cacheId, Consumer<GetCacheHashResult<I>> c) {
        cacheResponseObservers.getCacheHash(requestId, cacheId, c);
        rbPublisher.getCacheHash(requestId, cacheId);
    }

    @Override
    public void getAllCacheStats(String requestId) {
        rbPublisher.getAllCacheStats(requestId);
    }

    @Override
    public void getAllCacheStats(String requestId, Consumer<CacheStatsResult<I>> c) {
        cacheResponseObservers.getAllCacheStats(requestId, c);
        rbPublisher.getAllCacheStats(requestId);
    }

    @Override
    public void getAllTimers(String requestId) {
        rbPublisher.getAllTimers(requestId);
    }

    @Override
    public void getAllTimers(String requestId, Consumer<AllTimersResult<I, K>> c) {
        cacheResponseObservers.getAllTimers(requestId, c);
        rbPublisher.getAllTimers(requestId);
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot) {
        rbPublisher.sendCacheSubscribe(requestId, cacheId, sendSnapshot);
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot) {
        rbPublisher.sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot);
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, boolean sendSnapshot, Consumer<CacheSubscriptionResult<I,K,V>> c) {
        cacheResponseObservers.sendCacheSubscribe(requestId, cacheId, sendSnapshot, c);
        rbPublisher.sendCacheSubscribe(requestId, cacheId, sendSnapshot);
    }

    @Override
    public void sendCacheSubscribe(String requestId, List<BI> cacheId, List<BK> keys, List<SubscriptionMode> modes, boolean sendSnapshot, Consumer<CacheSubscriptionResult<I,K,V>> c) {
        cacheResponseObservers.sendCacheSubscribe(requestId, cacheId, sendSnapshot, c);
        rbPublisher.sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot);
    }

    @Override
    public void sendCacheUnsubscribe(String requestId, BI cacheId) {
        rbPublisher.sendCacheUnsubscribe(requestId, cacheId);
    }

    @Override
    public void sendCacheUnsubscribe(String requestId, BI cacheId, Consumer<CacheUnsubscribeResult<I>> c) {
        cacheResponseObservers.sendCacheUnsubscribe(requestId, cacheId, c);
        rbPublisher.sendCacheUnsubscribe(requestId, cacheId);
    }

    @Override
    public void sendBulkOperationsRequest(String requestId, BulkOpsRequest request) {
        rbPublisher.sendBulkOperationsRequest(requestId, request);
    }

    @Override
    public void sendBulkOperationsRequest(String requestId, BulkOpsRequest request, Consumer<BulkCacheOpsResult<I,K,V>> consumer) {
        cacheResponseObservers.sendBulkOperationsRequest(requestId, request, consumer);
        rbPublisher.sendBulkOperationsRequest(requestId, request);
    }

    @Override
    public void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl) {
        rbPublisher.incrementCounter(requestId, cacheId, key, amount, ttl);
    }

    @Override
    public void incrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<IncrementCounterResult<I, K>> c) {
        cacheResponseObservers.incrementCounter(requestId, cacheId, key, amount, ttl, c);
        rbPublisher.incrementCounter(requestId, cacheId, key, amount, ttl);
    }

    @Override
    public void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl) {
        rbPublisher.decrementCounter(requestId, cacheId, key, amount, ttl);
    }

    @Override
    public void decrementCounter(String requestId, BI cacheId, BK key, long amount, long ttl, Consumer<DecrementCounterResult<I, K>> c) {
        cacheResponseObservers.decrementCounter(requestId, cacheId, key, amount, ttl, c);
        rbPublisher.decrementCounter(requestId, cacheId, key, amount, ttl);
    }

    @Override
    public void setCounter(String requestId, BI cacheId, BK key, long value, long ttl) {
        rbPublisher.setCounter(requestId, cacheId, key, value, ttl);
    }

    @Override
    public void setCounter(String requestId, BI cacheId, BK key, long value, long ttl, Consumer<SetCounterResult<I, K>> c) {
        cacheResponseObservers.setCounter(requestId, cacheId, key, value, ttl, c);
        rbPublisher.setCounter(requestId, cacheId, key, value, ttl);
    }

    @Override
    public void handleCacheEntryResult(GetCacheEntryResult<I, K, V> getCacheEntryResult) {
        cacheResponseHandler.handleCacheEntryResult(getCacheEntryResult);
    }

    @Override
    public void handleAllCacheEntries(GetAllCacheEntriesResult<I, K, V> getCacheEntriesResult) {
        cacheResponseHandler.handleAllCacheEntries(getCacheEntriesResult);
    }

    @Override
    public void handleCacheHash(GetCacheHashResult<I> getCacheHashResult) {
        cacheResponseHandler.handleCacheHash(getCacheHashResult);
    }

    @Override
    public void handleCacheCreated(CreateCacheResult<I> createCacheResult) {
        cacheResponseHandler.handleCacheCreated(createCacheResult);
    }

    @Override
    public void handleCacheEntryCreated(AddCacheEntryResult<I, K> addCacheEntryResult) {
        cacheResponseHandler.handleCacheEntryCreated(addCacheEntryResult);
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult) {
        cacheResponseHandler.handleCacheEntryRemoved(removeCacheEntryResult);
    }

    @Override
    public void handleItemRemovalCancelled(CancelItemRemovalResult<I, K> cancelItemRemovalResult) {
        cacheResponseHandler.handleItemRemovalCancelled(cancelItemRemovalResult);
    }

    @Override
    public void handleCacheEntryPatched(PatchValueResult<I, K, V> patchValueResult) {
        cacheResponseHandler.handleCacheEntryPatched(patchValueResult);
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> clearCacheResult) {
        cacheResponseHandler.handleCacheCleared(clearCacheResult);
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> deleteCacheResult) {
        cacheResponseHandler.handleCacheDeleted(deleteCacheResult);
    }

    @Override
    public void handleAllCacheStats(CacheStatsResult<I> statsResult) {
        cacheResponseHandler.handleAllCacheStats(statsResult);
    }

    @Override
    public void handleAllTimers(AllTimersResult<I, K> allTimersResult) {
        cacheResponseHandler.handleAllTimers(allTimersResult);
    }

    @Override
    public void handleCacheSubscribeResponse(CacheSubscriptionResult<I,K,V> cacheSubscriptionResult) {
        cacheResponseHandler.handleCacheSubscribeResponse(cacheSubscriptionResult);
    }

    @Override
    public void handleCacheUnsubscribeResponse(CacheUnsubscribeResult<I> cacheUnsubscribeResult) {
        cacheResponseHandler.handleCacheUnsubscribeResponse(cacheUnsubscribeResult);
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> cacheEntryUpdateResult) {
        cacheResponseHandler.handleCacheEntryUpdated(cacheEntryUpdateResult);
    }

    @Override
    public void handleBulkOperationsResult(BulkCacheOpsResult<I, K, V> bulkCacheOpsResult) {
        cacheResponseHandler.handleBulkOperationsResult(bulkCacheOpsResult);
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        cacheResponseHandler.handleCounterIncremented(result);
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        cacheResponseHandler.handleCounterDecremented(result);
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        cacheResponseHandler.handleCounterSet(result);
    }
}
