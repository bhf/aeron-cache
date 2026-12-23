package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * Zero-copy counterpart of {@link ReusableStringCountersCacheResponseDecoder}: decodes counter
 * responses into buffer-backed {@link ReusableBytes} id/key fields by wrapping each var-data field as
 * a view over the inbound message instead of materialising an intermediate String. Counter values stay
 * {@link ReusableLong} (fixed-length). For the hot data-plane ops (increment, decrement, set, get, add,
 * remove, all-entries, hash) requestId is decoded zero-copy into the result's
 * {@link com.bhf.aeroncache.models.RequestId} flyweight, so the single-agent gateway can correlate the
 * response with a byte probe; cold/admin ops leave requestId a String, matched by the inherited String store.
 */
public class ReusableBytesCountersCacheResponseDecoder implements CountersCacheResponseDecoder<ReusableBytes, ReusableBytes, ReusableLong> {

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final CreateCounterCacheResponseDecoder cacheCreatedDecoder = new CreateCounterCacheResponseDecoder();
    private final AllCounterCacheEntriesResultDecoder allCacheEntriesResultDecoder = new AllCounterCacheEntriesResultDecoder();
    private final CounterCacheEntryResultDecoder getCacheEntryDecoder = new CounterCacheEntryResultDecoder();
    private final AddCounterResponseDecoder addCacheEntryDecoder = new AddCounterResponseDecoder();
    private final RemoveCounterResponseDecoder cacheEntryRemovedDecoder = new RemoveCounterResponseDecoder();
    private final CounterItemRemovalCancelledDecoder itemRemovalCancelledDecoder = new CounterItemRemovalCancelledDecoder();
    private final ClearCounterCacheResponseDecoder cacheClearedDecoder = new ClearCounterCacheResponseDecoder();
    private final DeleteCounterCacheResponseDecoder cacheDeletedDecoder = new DeleteCounterCacheResponseDecoder();

    private final IncrementCounterResponseDecoder incrementCounterResponseDecoder = new IncrementCounterResponseDecoder();
    private final DecrementCounterResponseDecoder decrementCounterResponseDecoder = new DecrementCounterResponseDecoder();
    private final SetCounterResponseDecoder setCounterResponseDecoder = new SetCounterResponseDecoder();
    private final CounterCacheSubscriptionResponseDecoder cacheSubscriptionResponseDecoder = new CounterCacheSubscriptionResponseDecoder();
    private final CounterCacheUnsubscribeResponseDecoder cacheUnsubscribeResponseDecoder = new CounterCacheUnsubscribeResponseDecoder();
    private final AllCounterCacheStatsResultDecoder allCacheStatsResultDecoder = new AllCounterCacheStatsResultDecoder();
    private final CounterCacheHashResultDecoder cacheHashResultDecoder = new CounterCacheHashResultDecoder();
    private final CounterCacheEntryUpdateDecoder cacheEntryUpdateDecoder = new CounterCacheEntryUpdateDecoder();
    private final AllTimersResultDecoder allTimersResultDecoder = new AllTimersResultDecoder();

    private final UnsafeBuffer cacheIdView = new UnsafeBuffer();
    private final UnsafeBuffer keyView = new UnsafeBuffer();
    private final UnsafeBuffer requestIdView = new UnsafeBuffer();

    @Override
    public void decodeIncrementCounterResponse(DirectBuffer buffer, int offset, IncrementCounterResult<ReusableBytes, ReusableBytes> result) {
        incrementCounterResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        result.clear();
        result.setCounterValue(incrementCounterResponseDecoder.counterValue());
        result.setStatus(getOperationStatus(incrementCounterResponseDecoder.status()));
        incrementCounterResponseDecoder.wrapCacheId(cacheIdView);
        result.getCacheId().copyFrom(cacheIdView);
        incrementCounterResponseDecoder.wrapRequestId(requestIdView);
        result.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        incrementCounterResponseDecoder.wrapCounterId(keyView);
        result.getKey().copyFrom(keyView);
    }

    @Override
    public void decodeDecrementCounterResponse(DirectBuffer buffer, int offset, DecrementCounterResult<ReusableBytes, ReusableBytes> result) {
        decrementCounterResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        result.clear();
        result.setCounterValue(decrementCounterResponseDecoder.counterValue());
        result.setStatus(getOperationStatus(decrementCounterResponseDecoder.status()));
        decrementCounterResponseDecoder.wrapCacheId(cacheIdView);
        result.getCacheId().copyFrom(cacheIdView);
        decrementCounterResponseDecoder.wrapRequestId(requestIdView);
        result.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        decrementCounterResponseDecoder.wrapCounterId(keyView);
        result.getKey().copyFrom(keyView);
    }

    @Override
    public void decodeSetCounterResponse(DirectBuffer buffer, int offset, SetCounterResult<ReusableBytes, ReusableBytes> result) {
        setCounterResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        result.clear();
        result.setCounterValue(setCounterResponseDecoder.counterValue());
        result.setStatus(getOperationStatus(setCounterResponseDecoder.status()));
        setCounterResponseDecoder.wrapCacheId(cacheIdView);
        result.getCacheId().copyFrom(cacheIdView);
        setCounterResponseDecoder.wrapRequestId(requestIdView);
        result.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        setCounterResponseDecoder.wrapCounterId(keyView);
        result.getKey().copyFrom(keyView);
    }

    @Override
    public void decodeCacheCreated(DirectBuffer buffer, int offset, CreateCacheResult<ReusableBytes> createCacheResult) {
        cacheCreatedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(cacheCreatedDecoder.status());
        cacheCreatedDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheCreatedDecoder.requestId();

        createCacheResult.clear();
        createCacheResult.getCacheId().copyFrom(cacheIdView);
        createCacheResult.setRequestId(requestId);
        createCacheResult.setStatus(status);
    }

    @Override
    public void decodeAllCacheEntriesResult(DirectBuffer buffer, int offset, GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableLong> getCacheEntriesResult) {
        allCacheEntriesResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allCacheEntriesResultDecoder.status());
        var eob = allCacheEntriesResultDecoder.endOfBatch();
        // Read the fixed-length hash before iterating the var-length items group (SBE field order).
        var hash = allCacheEntriesResultDecoder.hash();

        getCacheEntriesResult.clear();
        getCacheEntriesResult.setStatus(status);
        getCacheEntriesResult.setEndOfBatch(eob == BooleanType.T);
        getCacheEntriesResult.setHash(hash);

        for (AllCounterCacheEntriesResultDecoder.ItemsDecoder entry : allCacheEntriesResultDecoder.items()) {
            var valLong = entry.counterValue();
            entry.wrapKey(keyView);
            var resKey = new ReusableBytes();
            resKey.copyFrom(keyView);
            var resVal = new ReusableLong();
            resVal.copyFrom(valLong);
            getCacheEntriesResult.getValues().put(resKey, resVal);
        }

        allCacheEntriesResultDecoder.wrapRequestId(requestIdView);
        getCacheEntriesResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());

        allCacheEntriesResultDecoder.wrapCacheId(cacheIdView);
        getCacheEntriesResult.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeCacheHashResult(DirectBuffer buffer, int offset, GetCacheHashResult<ReusableBytes> getCacheHashResult) {
        cacheHashResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Read fixed-length fields (status, hash) before the var-length data fields (SBE field order).
        var status = getOperationStatus(cacheHashResultDecoder.status());
        var hash = cacheHashResultDecoder.hash();
        cacheHashResultDecoder.wrapCacheId(cacheIdView);
        cacheHashResultDecoder.wrapRequestId(requestIdView);

        getCacheHashResult.clear();
        getCacheHashResult.getCacheId().copyFrom(cacheIdView);
        getCacheHashResult.setHash(hash);
        getCacheHashResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        getCacheHashResult.setStatus(status);
    }

    @Override
    public void decodeGetCacheEntryResult(DirectBuffer buffer, int offset, GetCacheEntryResult<ReusableBytes, ReusableBytes, ReusableLong> getCacheEntryResult) {
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(getCacheEntryDecoder.status());
        var value = getCacheEntryDecoder.counterValue();
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        getCacheEntryDecoder.wrapRequestId(requestIdView);

        getCacheEntryResult.clear();
        var resVal = new ReusableLong();
        resVal.copyFrom(value);
        getCacheEntryResult.setStatus(status);
        getCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        getCacheEntryResult.getEntryKey().copyFrom(keyView);
        getCacheEntryResult.getEntryValue().copyFrom(resVal);
        getCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
    }

    @Override
    public void decodeAddCacheEntryResult(DirectBuffer buffer, int offset, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult) {
        addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(addCacheEntryDecoder.status());
        addCacheEntryDecoder.wrapCacheId(cacheIdView);
        addCacheEntryDecoder.wrapRequestId(requestIdView);
        addCacheEntryDecoder.wrapCounterId(keyView);

        addCacheEntryResult.clear();
        addCacheEntryResult.setStatus(status);
        addCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        addCacheEntryResult.getEntryKey().copyFrom(keyView);
        addCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
    }

    @Override
    public void decodePatchValueResult(DirectBuffer buffer, int offset, PatchValueResult<ReusableBytes, ReusableBytes, ReusableLong> patchValueResult) {
        throw new UnsupportedOperationException("Patch value is not supported for counter caches");
    }

    @Override
    public void decodeCacheEntryRemoved(DirectBuffer buffer, int offset, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult) {
        cacheEntryRemovedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var counterValue = cacheEntryRemovedDecoder.counterValue();
        var status = getOperationStatus(cacheEntryRemovedDecoder.status());
        cacheEntryRemovedDecoder.wrapCacheId(cacheIdView);
        cacheEntryRemovedDecoder.wrapRequestId(requestIdView);
        cacheEntryRemovedDecoder.wrapCounterId(keyView);

        removeCacheEntryResult.clear();
        removeCacheEntryResult.setStatus(status);
        removeCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryResult.getKey().copyFrom(keyView);
        removeCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
    }

    @Override
    public void decodeItemRemovalCancelled(DirectBuffer buffer, int offset, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult) {
        itemRemovalCancelledDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(itemRemovalCancelledDecoder.status());
        itemRemovalCancelledDecoder.wrapCacheId(cacheIdView);
        itemRemovalCancelledDecoder.wrapKey(keyView);
        var requestId = itemRemovalCancelledDecoder.requestId();

        cancelItemRemovalResult.clear();
        cancelItemRemovalResult.setStatus(status);
        cancelItemRemovalResult.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalResult.getKey().copyFrom(keyView);
        cancelItemRemovalResult.setRequestId(requestId);
        cancelItemRemovalResult.setCancelled(status == CacheOperationStatus.SUCCESS);
    }

    @Override
    public void decodeCacheCleared(DirectBuffer buffer, int offset, ClearCacheResult<ReusableBytes> clearCacheResult) {
        cacheClearedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheClearedDecoder.status());
        cacheClearedDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheClearedDecoder.requestId();

        clearCacheResult.clear();
        clearCacheResult.getCacheId().copyFrom(cacheIdView);
        clearCacheResult.setRequestId(requestId);
        clearCacheResult.setStatus(status);
    }

    @Override
    public void decodeCacheDeleted(DirectBuffer buffer, int offset, DeleteCacheResult<ReusableBytes> deleteCacheResult) {
        cacheDeletedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheDeletedDecoder.status());
        cacheDeletedDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheDeletedDecoder.requestId();

        deleteCacheResult.clear();
        deleteCacheResult.getCacheId().copyFrom(cacheIdView);
        deleteCacheResult.setRequestId(requestId);
        deleteCacheResult.setStatus(status);
    }

    @Override
    public void decodeCacheSubscribeResult(DirectBuffer buffer, int offset, CacheSubscriptionResult<ReusableBytes, ReusableBytes, ReusableLong> cacheSubscriptionResult) {
        cacheSubscriptionResult.clear();

        if (cacheSubscriptionResult.getEntries() != null) {
            cacheSubscriptionResult.getEntries().clear();
        }

        cacheSubscriptionResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheSubscriptionResponseDecoder.status());
        var isEob = cacheSubscriptionResponseDecoder.isEob() == BooleanType.T;
        cacheSubscriptionResult.setEob(isEob);

        for (var item : cacheSubscriptionResponseDecoder.items()) {
            var val = new ReusableLong();
            val.copyFrom(item.counterValue());
            item.wrapCounterId(keyView);
            var key = new ReusableBytes();
            key.copyFrom(keyView);
            cacheSubscriptionResult.getEntries().put(key, val);
            item.wrapCacheId(cacheIdView);
        }

        cacheSubscriptionResponseDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheSubscriptionResponseDecoder.requestId();

        cacheSubscriptionResult.getCacheId().copyFrom(cacheIdView);
        cacheSubscriptionResult.setStatus(status);
        cacheSubscriptionResult.setRequestId(requestId);
    }

    @Override
    public void decodeCacheUnsubscribeResult(DirectBuffer buffer, int offset, CacheUnsubscribeResult<ReusableBytes> cacheUnsubscribeResult) {
        cacheUnsubscribeResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheUnsubscribeResponseDecoder.status());
        cacheUnsubscribeResponseDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheUnsubscribeResponseDecoder.requestId();

        cacheUnsubscribeResult.clear();
        cacheUnsubscribeResult.getCacheId().copyFrom(cacheIdView);
        cacheUnsubscribeResult.setRequestId(requestId);
        cacheUnsubscribeResult.setStatus(status);
    }

    @Override
    public void decodeCacheEntryUpdated(DirectBuffer buffer, int offset, CacheEntryUpdateResult<ReusableBytes, ReusableBytes, ReusableLong> cacheEntryUpdateResult) {
        cacheEntryUpdateDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        cacheEntryUpdateDecoder.wrapCacheId(cacheIdView);
        cacheEntryUpdateDecoder.wrapKey(keyView);
        var value = cacheEntryUpdateDecoder.value();
        var requestId = cacheEntryUpdateDecoder.requestId();

        cacheEntryUpdateResult.clear();
        cacheEntryUpdateResult.getCacheId().copyFrom(cacheIdView);
        cacheEntryUpdateResult.setRequestId(requestId);
        cacheEntryUpdateResult.getKey().copyFrom(keyView);
        cacheEntryUpdateResult.getValue().copyFrom(value);
    }

    @Override
    public void decodeBulkCacheOpsResult(DirectBuffer buffer, int offset, BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableLong> bulkCacheOpsResult) {

    }

    @Override
    public void decodeAllCacheStatsResult(DirectBuffer buffer, int offset, CacheStatsResult<ReusableBytes> cacheStatsResult) {
        allCacheStatsResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allCacheStatsResultDecoder.status());
        cacheStatsResult.clear();
        cacheStatsResult.setOperationStatus(status);

        for (AllCounterCacheStatsResultDecoder.StatsDecoder item : allCacheStatsResultDecoder.stats()) {
            var added = item.added();
            var removed = item.removed();
            var cleared = item.cleared();
            var size = item.size();
            item.wrapCacheId(cacheIdView);
            var id = new ReusableBytes();
            id.copyFrom(cacheIdView);
            var stats = new CacheStats<>(id);
            stats.addedCount = added;
            stats.removedCount = removed;
            stats.clearedCount = cleared;
            stats.size = size;
            cacheStatsResult.getStats().add(stats);
        }

        var requestId = allCacheStatsResultDecoder.requestId();
        cacheStatsResult.setRequestId(requestId);
    }

    @Override
    public void decodeAllTimersResult(DirectBuffer buffer, int offset, AllTimersResult<ReusableBytes, ReusableBytes> allTimersResult) {
        allTimersResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allTimersResultDecoder.status());
        allTimersResult.clear();
        allTimersResult.setOperationStatus(status);
        allTimersResult.setEndOfBatch(allTimersResultDecoder.endOfBatch() == BooleanType.T);

        for (AllTimersResultDecoder.TimersDecoder item : allTimersResultDecoder.timers()) {
            var timerType = getTimerType(item.timerType());
            var deadline = item.deadline();
            item.wrapCacheId(cacheIdView);
            item.wrapKey(keyView);

            var cacheId = new ReusableBytes();
            cacheId.copyFrom(cacheIdView);
            var key = new ReusableBytes();
            key.copyFrom(keyView);

            var timerDetails = new TimerDetails<>(cacheId, key);
            timerDetails.timerType = timerType;
            timerDetails.deadline = deadline;
            allTimersResult.getTimers().add(timerDetails);
        }

        var requestId = allTimersResultDecoder.requestId();
        allTimersResult.setRequestId(requestId);
    }

    private static com.bhf.aeroncache.models.results.TimerType getTimerType(com.bhf.aeroncache.messages.TimerType timerType) {
        return timerType == com.bhf.aeroncache.messages.TimerType.COUNTER
                ? com.bhf.aeroncache.models.results.TimerType.COUNTER
                : com.bhf.aeroncache.models.results.TimerType.CACHE;
    }

    private com.bhf.aeroncache.models.results.CacheOperationStatus getOperationStatus(com.bhf.aeroncache.messages.OperationStatus status) {
        if (status == null) {
            return com.bhf.aeroncache.models.results.CacheOperationStatus.ERROR;
        }
        switch(status){
            case CACHE_EXISTS -> { return CacheOperationStatus.CACHE_EXISTS; }
            case DUPLICATE_SUBSCRIPTION -> { return CacheOperationStatus.DUPLICATE_SUBSCRIPTION; }
            case SUCCESS -> { return com.bhf.aeroncache.models.results.CacheOperationStatus.SUCCESS; }
            case UNKNOWN_KEY -> { return CacheOperationStatus.UNKNOWN_KEY; }
            case UNKNOWN_CACHE -> { return CacheOperationStatus.UNKNOWN_CACHE; }
            case UNKNOWN_SUBSCRIPTION -> { return CacheOperationStatus.UNKNOWN_SUBSCRIPTION; }
            case NULL_VAL -> { return CacheOperationStatus.NULL_VAL; }
            default -> { return com.bhf.aeroncache.models.results.CacheOperationStatus.ERROR; }
        }
    }
}
