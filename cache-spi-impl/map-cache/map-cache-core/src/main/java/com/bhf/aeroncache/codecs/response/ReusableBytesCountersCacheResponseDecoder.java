package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * Zero-copy counterpart of {@link ReusableStringCountersCacheResponseDecoder}: wraps each var-data field as a view
 * over the inbound message into buffer-backed {@link ReusableBytes} id/key fields; counter values stay
 * {@link ReusableLong}. Hot data-plane ops decode requestId zero-copy into a flyweight; cold/admin ops leave it a String.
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

    // One each, as a result of either kind may still be in use when the other is decoded.
    private final DecodedEntries<ReusableLong> allEntries = new DecodedEntries<>(ReusableLong::new);
    private final DecodedEntries<ReusableLong> subscriptionEntries = new DecodedEntries<>(ReusableLong::new);
    private final DecodedItems<TimerDetails<ReusableBytes, ReusableBytes>> decodedTimers =
            new DecodedItems<>(() -> new TimerDetails<>(new ReusableBytes(), new ReusableBytes()));
    private final DecodedItems<CacheStats<ReusableBytes>> decodedStats =
            new DecodedItems<>(() -> new CacheStats<>(new ReusableBytes()));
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
        cacheCreatedDecoder.wrapRequestId(requestIdView);

        createCacheResult.clear();
        createCacheResult.getCacheId().copyFrom(cacheIdView);
        createCacheResult.requestId().wrapRequestId(requestIdView);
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

        allEntries.clear();
        getCacheEntriesResult.setValues(allEntries);
        for (AllCounterCacheEntriesResultDecoder.ItemsDecoder entry : allCacheEntriesResultDecoder.items()) {
            var valLong = entry.counterValue();
            entry.wrapKey(keyView);
            var decoded = allEntries.next();
            decoded.getKey().copyFrom(keyView);
            decoded.getValue().set(valLong);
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
        getCacheEntryResult.setStatus(status);
        getCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        getCacheEntryResult.getEntryKey().copyFrom(keyView);
        getCacheEntryResult.getEntryValue().set(value);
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
        itemRemovalCancelledDecoder.wrapRequestId(requestIdView);

        cancelItemRemovalResult.clear();
        cancelItemRemovalResult.setStatus(status);
        cancelItemRemovalResult.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalResult.getKey().copyFrom(keyView);
        cancelItemRemovalResult.requestId().wrapRequestId(requestIdView);
        cancelItemRemovalResult.setCancelled(status == CacheOperationStatus.SUCCESS);
    }

    @Override
    public void decodeCacheCleared(DirectBuffer buffer, int offset, ClearCacheResult<ReusableBytes> clearCacheResult) {
        cacheClearedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheClearedDecoder.status());
        cacheClearedDecoder.wrapCacheId(cacheIdView);
        cacheClearedDecoder.wrapRequestId(requestIdView);

        clearCacheResult.clear();
        clearCacheResult.getCacheId().copyFrom(cacheIdView);
        clearCacheResult.requestId().wrapRequestId(requestIdView);
        clearCacheResult.setStatus(status);
    }

    @Override
    public void decodeCacheDeleted(DirectBuffer buffer, int offset, DeleteCacheResult<ReusableBytes> deleteCacheResult) {
        cacheDeletedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheDeletedDecoder.status());
        cacheDeletedDecoder.wrapCacheId(cacheIdView);
        cacheDeletedDecoder.wrapRequestId(requestIdView);

        deleteCacheResult.clear();
        deleteCacheResult.getCacheId().copyFrom(cacheIdView);
        deleteCacheResult.requestId().wrapRequestId(requestIdView);
        deleteCacheResult.setStatus(status);
    }

    @Override
    public void decodeCacheSubscribeResult(DirectBuffer buffer, int offset, CacheSubscriptionResult<ReusableBytes, ReusableBytes, ReusableLong> cacheSubscriptionResult) {
        cacheSubscriptionResult.clear();

        cacheSubscriptionResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheSubscriptionResponseDecoder.status());
        var isEob = cacheSubscriptionResponseDecoder.isEob() == BooleanType.T;
        cacheSubscriptionResult.setEob(isEob);

        subscriptionEntries.clear();
        cacheSubscriptionResult.setEntries(subscriptionEntries);
        for (var item : cacheSubscriptionResponseDecoder.items()) {
            var decoded = subscriptionEntries.next();
            decoded.getValue().set(item.counterValue());
            item.wrapCounterId(keyView);
            decoded.getKey().copyFrom(keyView);
            item.wrapCacheId(cacheIdView);
        }

        cacheSubscriptionResponseDecoder.wrapCacheId(cacheIdView);
        cacheSubscriptionResponseDecoder.wrapRequestId(requestIdView);

        cacheSubscriptionResult.getCacheId().copyFrom(cacheIdView);
        cacheSubscriptionResult.setStatus(status);
        cacheSubscriptionResult.requestId().wrapRequestId(requestIdView);
    }

    @Override
    public void decodeCacheUnsubscribeResult(DirectBuffer buffer, int offset, CacheUnsubscribeResult<ReusableBytes> cacheUnsubscribeResult) {
        cacheUnsubscribeResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheUnsubscribeResponseDecoder.status());
        cacheUnsubscribeResponseDecoder.wrapCacheId(cacheIdView);
        cacheUnsubscribeResponseDecoder.wrapRequestId(requestIdView);

        cacheUnsubscribeResult.clear();
        cacheUnsubscribeResult.getCacheId().copyFrom(cacheIdView);
        cacheUnsubscribeResult.requestId().wrapRequestId(requestIdView);
        cacheUnsubscribeResult.setStatus(status);
    }

    @Override
    public void decodeCacheEntryUpdated(DirectBuffer buffer, int offset, CacheEntryUpdateResult<ReusableBytes, ReusableBytes, ReusableLong> cacheEntryUpdateResult) {
        cacheEntryUpdateDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        cacheEntryUpdateDecoder.wrapCacheId(cacheIdView);
        cacheEntryUpdateDecoder.wrapKey(keyView);
        var value = cacheEntryUpdateDecoder.value();
        cacheEntryUpdateDecoder.wrapRequestId(requestIdView);

        cacheEntryUpdateResult.clear();
        cacheEntryUpdateResult.getCacheId().copyFrom(cacheIdView);
        cacheEntryUpdateResult.requestId().wrapRequestId(requestIdView);
        cacheEntryUpdateResult.getKey().copyFrom(keyView);
        cacheEntryUpdateResult.getValue().set(value);
    }

    @Override
    public void decodeBulkCacheOpsResult(DirectBuffer buffer, int offset, BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableLong> bulkCacheOpsResult) {

    }

    @Override
    public void decodeAllCacheStatsResult(DirectBuffer buffer, int offset, CacheStatsResult<ReusableBytes> cacheStatsResult) {
        allCacheStatsResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allCacheStatsResultDecoder.status());
        cacheStatsResult.clear();
        decodedStats.reset();
        cacheStatsResult.setOperationStatus(status);

        for (AllCounterCacheStatsResultDecoder.StatsDecoder item : allCacheStatsResultDecoder.stats()) {
            var added = item.added();
            var removed = item.removed();
            var cleared = item.cleared();
            var size = item.size();
            item.wrapCacheId(cacheIdView);
            var stats = decodedStats.next();
            stats.getCacheId().copyFrom(cacheIdView);
            stats.addedCount = added;
            stats.removedCount = removed;
            stats.clearedCount = cleared;
            stats.size = size;
            cacheStatsResult.getStats().add(stats);
        }

        allCacheStatsResultDecoder.wrapRequestId(requestIdView);
        cacheStatsResult.requestId().wrapRequestId(requestIdView);
    }

    @Override
    public void decodeAllTimersResult(DirectBuffer buffer, int offset, AllTimersResult<ReusableBytes, ReusableBytes> allTimersResult) {
        allTimersResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allTimersResultDecoder.status());
        allTimersResult.clear();
        decodedTimers.reset();
        allTimersResult.setOperationStatus(status);
        allTimersResult.setEndOfBatch(allTimersResultDecoder.endOfBatch() == BooleanType.T);

        for (AllTimersResultDecoder.TimersDecoder item : allTimersResultDecoder.timers()) {
            var timerType = getTimerType(item.timerType());
            var deadline = item.deadline();
            item.wrapCacheId(cacheIdView);
            item.wrapKey(keyView);

            var timerDetails = decodedTimers.next();
            timerDetails.getCacheId().copyFrom(cacheIdView);
            timerDetails.getKey().copyFrom(keyView);
            timerDetails.timerType = timerType;
            timerDetails.deadline = deadline;
            allTimersResult.getTimers().add(timerDetails);
        }

        allTimersResultDecoder.wrapRequestId(requestIdView);
        allTimersResult.requestId().wrapRequestId(requestIdView);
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
