package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * Zero-copy counterpart of {@link ReusableStringCacheResponseDecoder}: wraps each var-data field as a view over
 * the inbound message into buffer-backed {@link ReusableBytes} results. Hot data-plane ops decode requestId
 * zero-copy into a flyweight; cold/admin ops leave it a String.
 */
public class ReusableBytesCacheResponseDecoder implements CacheResponseDecoder<ReusableBytes, ReusableBytes, ReusableBytes> {

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final CacheCreatedDecoder cacheCreatedDecoder = new CacheCreatedDecoder();
    private final AllCacheEntriesResultDecoder allCacheEntriesResultDecoder = new AllCacheEntriesResultDecoder();
    private final CacheEntryResultDecoder getCacheEntryDecoder = new CacheEntryResultDecoder();
    private final CacheEntryPatchedDecoder cacheEntryPatchedDecoder = new CacheEntryPatchedDecoder();
    private final CacheEntryCreatedDecoder addCacheEntryDecoder = new CacheEntryCreatedDecoder();
    private final CacheEntryRemovedDecoder cacheEntryRemovedDecoder = new CacheEntryRemovedDecoder();
    private final CacheItemRemovalCancelledDecoder itemRemovalCancelledDecoder = new CacheItemRemovalCancelledDecoder();
    private final CacheClearedDecoder cacheClearedDecoder = new CacheClearedDecoder();
    private final CacheDeletedDecoder cacheDeletedDecoder = new CacheDeletedDecoder();
    private final AllCacheStatsResultDecoder allCacheStatsResultDecoder = new AllCacheStatsResultDecoder();
    private final CacheHashResultDecoder cacheHashResultDecoder = new CacheHashResultDecoder();
    private final AllTimersResultDecoder allTimersResultDecoder = new AllTimersResultDecoder();
    private final CacheSubscriptionResponseDecoder cacheSubscriptionResponseDecoder = new CacheSubscriptionResponseDecoder();
    private final CacheUnsubscribeResponseDecoder cacheUnsubscribeResponseDecoder = new CacheUnsubscribeResponseDecoder();
    private final CacheEntryUpdateDecoder cacheEntryUpdateDecoder = new CacheEntryUpdateDecoder();
    private final BulkOperationResponseDecoder bulkOperationResponseDecoder = new BulkOperationResponseDecoder();

    private final UnsafeBuffer cacheIdView = new UnsafeBuffer();

    // One each, as a result of either kind may still be in use when the other is decoded.
    private final DecodedEntries<ReusableBytes> allEntries = new DecodedEntries<>(ReusableBytes::new);
    private final DecodedEntries<ReusableBytes> subscriptionEntries = new DecodedEntries<>(ReusableBytes::new);
    private final DecodedTimers decodedTimers = new DecodedTimers();
    private final UnsafeBuffer keyView = new UnsafeBuffer();
    private final UnsafeBuffer valueView = new UnsafeBuffer();
    private final UnsafeBuffer requestIdView = new UnsafeBuffer();
    private final RequestId bulkRequestId = new RequestId();
    private final ReusableBytes bulkCacheId = new ReusableBytes();
    private final ReusableBytes bulkKey = new ReusableBytes();
    private final ReusableBytes bulkValue = new ReusableBytes();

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

    private CacheOperationStatus getOperationStatus(OperationStatus status) {
        switch(status){
            case OperationStatus.CACHE_EXISTS -> {
                return CacheOperationStatus.CACHE_EXISTS;
            }
            case OperationStatus.DUPLICATE_SUBSCRIPTION -> {
                return CacheOperationStatus.DUPLICATE_SUBSCRIPTION;
            }
            case OperationStatus.UNKNOWN_CACHE -> {
                return CacheOperationStatus.UNKNOWN_CACHE;
            }
            case OperationStatus.UNKNOWN_KEY -> {
                return CacheOperationStatus.UNKNOWN_KEY;
            }
            case OperationStatus.UNKNOWN_SUBSCRIPTION -> {
                return CacheOperationStatus.UNKNOWN_SUBSCRIPTION;
            }
            case OperationStatus.SUCCESS -> {
                return CacheOperationStatus.SUCCESS;
            }
            case OperationStatus.NULL_VAL -> {
                return CacheOperationStatus.NULL_VAL;
            }
            case OperationStatus.NONE -> {
                return CacheOperationStatus.NONE;
            }
            case OperationStatus.ERROR -> {
                return CacheOperationStatus.ERROR;
            }
        }

        return CacheOperationStatus.NONE;
    }

    @Override
    public void decodeAllCacheEntriesResult(DirectBuffer buffer, int offset, GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableBytes> getCacheEntriesResult) {
        allCacheEntriesResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allCacheEntriesResultDecoder.status());
        var eob = allCacheEntriesResultDecoder.endOfBatch();
        // Read the fixed-length hash before iterating the var-length items group (SBE field order).
        var hash = allCacheEntriesResultDecoder.hash();

        getCacheEntriesResult.clear();
        getCacheEntriesResult.setStatus(status);
        getCacheEntriesResult.setEndOfBatch(eob == BooleanType.T);
        getCacheEntriesResult.setHash(hash);

        allEntries.reset();
        for (AllCacheEntriesResultDecoder.ItemsDecoder item : allCacheEntriesResultDecoder.items()) {
            item.wrapKey(keyView);
            item.wrapValue(valueView);
            allEntries.next();
            allEntries.key().copyFrom(keyView);
            allEntries.value().copyFrom(valueView);
            getCacheEntriesResult.getValues().put(allEntries.key(), allEntries.value());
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
    public void decodeGetCacheEntryResult(DirectBuffer buffer, int offset, GetCacheEntryResult<ReusableBytes, ReusableBytes, ReusableBytes> getCacheEntryResult) {
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(getCacheEntryDecoder.status());
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        getCacheEntryDecoder.wrapValue(valueView);
        getCacheEntryDecoder.wrapRequestId(requestIdView);

        getCacheEntryResult.clear();
        getCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        getCacheEntryResult.getEntryKey().copyFrom(keyView);
        getCacheEntryResult.getEntryValue().copyFrom(valueView);
        getCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        getCacheEntryResult.setStatus(status);
    }

    @Override
    public void decodeAddCacheEntryResult(DirectBuffer buffer, int offset, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult) {
        addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(addCacheEntryDecoder.status());
        addCacheEntryDecoder.wrapCacheId(cacheIdView);
        addCacheEntryDecoder.wrapKey(keyView);
        addCacheEntryDecoder.wrapRequestId(requestIdView);

        addCacheEntryResult.clear();
        addCacheEntryResult.setEntryAdded(true);
        addCacheEntryResult.getEntryKey().copyFrom(keyView);
        addCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        addCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        addCacheEntryResult.setStatus(status);
    }

    @Override
    public void decodePatchValueResult(DirectBuffer buffer, int offset, PatchValueResult<ReusableBytes, ReusableBytes, ReusableBytes> patchValueResult) {
        cacheEntryPatchedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(cacheEntryPatchedDecoder.status());
        cacheEntryPatchedDecoder.wrapCacheId(cacheIdView);
        cacheEntryPatchedDecoder.wrapKey(keyView);
        cacheEntryPatchedDecoder.wrapRequestId(requestIdView);

        patchValueResult.clear();
        patchValueResult.getCacheId().copyFrom(cacheIdView);
        patchValueResult.getEntryKey().copyFrom(keyView);
        patchValueResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        patchValueResult.setStatus(status);
    }

    @Override
    public void decodeCacheEntryRemoved(DirectBuffer buffer, int offset, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult) {
        cacheEntryRemovedDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheEntryRemovedDecoder.status());
        cacheEntryRemovedDecoder.wrapCacheId(cacheIdView);
        cacheEntryRemovedDecoder.wrapKey(keyView);
        cacheEntryRemovedDecoder.wrapRequestId(requestIdView);

        removeCacheEntryResult.clear();
        removeCacheEntryResult.getKey().copyFrom(keyView);
        removeCacheEntryResult.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        removeCacheEntryResult.setStatus(status);
    }

    @Override
    public void decodeItemRemovalCancelled(DirectBuffer buffer, int offset, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult) {
        itemRemovalCancelledDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(itemRemovalCancelledDecoder.status());
        itemRemovalCancelledDecoder.wrapCacheId(cacheIdView);
        itemRemovalCancelledDecoder.wrapKey(keyView);
        var requestId = itemRemovalCancelledDecoder.requestId();

        cancelItemRemovalResult.clear();
        cancelItemRemovalResult.getKey().copyFrom(keyView);
        cancelItemRemovalResult.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalResult.setRequestId(requestId);
        cancelItemRemovalResult.setCancelled(status == CacheOperationStatus.SUCCESS);
        cancelItemRemovalResult.setStatus(status);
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
    public void decodeAllCacheStatsResult(DirectBuffer buffer, int offset, CacheStatsResult<ReusableBytes> cacheStatsResult) {
        allCacheStatsResultDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var status = getOperationStatus(allCacheStatsResultDecoder.status());
        cacheStatsResult.clear();
        cacheStatsResult.setOperationStatus(status);

        for (AllCacheStatsResultDecoder.StatsDecoder item : allCacheStatsResultDecoder.stats()) {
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

        var requestId = allTimersResultDecoder.requestId();
        allTimersResult.setRequestId(requestId);
    }

    private static com.bhf.aeroncache.models.results.TimerType getTimerType(com.bhf.aeroncache.messages.TimerType timerType) {
        return timerType == com.bhf.aeroncache.messages.TimerType.COUNTER
                ? com.bhf.aeroncache.models.results.TimerType.COUNTER
                : com.bhf.aeroncache.models.results.TimerType.CACHE;
    }

    @Override
    public void decodeCacheSubscribeResult(DirectBuffer buffer, int offset, CacheSubscriptionResult<ReusableBytes,ReusableBytes,ReusableBytes> cacheSubscriptionResult) {

        cacheSubscriptionResult.clear();

        if(cacheSubscriptionResult.getEntries()!=null) {
            cacheSubscriptionResult.getEntries().clear();
        }

        cacheSubscriptionResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var status = getOperationStatus(cacheSubscriptionResponseDecoder.status());
        var isEob = cacheSubscriptionResponseDecoder.isEob() == BooleanType.T;
        cacheSubscriptionResult.setEob(isEob);

        subscriptionEntries.reset();
        for (var item : cacheSubscriptionResponseDecoder.items()) {
            item.wrapKey(keyView);
            item.wrapValue(valueView);
            item.wrapCacheId(cacheIdView);
            subscriptionEntries.next();
            subscriptionEntries.key().copyFrom(keyView);
            subscriptionEntries.value().copyFrom(valueView);
            cacheSubscriptionResult.getEntries().put(subscriptionEntries.key(), subscriptionEntries.value());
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
        cacheUnsubscribeResult.setStatus(status);
        cacheUnsubscribeResult.setRequestId(requestId);
    }

    @Override
    public void decodeCacheEntryUpdated(DirectBuffer buffer, int offset, CacheEntryUpdateResult<ReusableBytes, ReusableBytes, ReusableBytes> cacheEntryUpdateResult) {
        cacheEntryUpdateDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var eventType = cacheEntryUpdateDecoder.eventType();
        cacheEntryUpdateDecoder.wrapCacheId(cacheIdView);
        cacheEntryUpdateDecoder.wrapKey(keyView);
        cacheEntryUpdateDecoder.wrapValue(valueView);
        // Byte-wrap requestId: the gateway fan-out writes it back out zero-copy, so a String here would be churn.
        cacheEntryUpdateDecoder.wrapRequestId(requestIdView);

        cacheEntryUpdateResult.clear();
        cacheEntryUpdateResult.getCacheId().copyFrom(cacheIdView);
        cacheEntryUpdateResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
        cacheEntryUpdateResult.getKey().copyFrom(keyView);
        cacheEntryUpdateResult.getValue().copyFrom(valueView);
        cacheEntryUpdateResult.setPatch(eventType == UpdateEventType.PATCH_ITEM);
    }

    @Override
    public void decodeBulkCacheOpsResult(DirectBuffer buffer, int offset, BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableBytes> bulkCacheOpsResult) {
        bulkCacheOpsResult.clear();
        bulkOperationResponseDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        bulkCacheOpsResult.setEndOfBatch(bulkOperationResponseDecoder.endOfBatch() == BooleanType.T);
        var itemsDecoder = bulkOperationResponseDecoder.items();

        for(var op: itemsDecoder) {
            // Views over the frame, copied by addOperationResult. Wrapped in the order the fields are encoded.
            op.wrapRequestId(requestIdView);
            op.wrapCacheId(cacheIdView);
            op.wrapKey(keyView);
            op.wrapValue(valueView);
            bulkRequestId.wrapRequestId(requestIdView);
            bulkCacheId.wrap(cacheIdView);
            bulkKey.wrap(keyView);
            bulkValue.wrap(valueView);

            bulkCacheOpsResult.addOperationResult(getOperationStatus(op.operationStatus()),
                    bulkRequestId, bulkCacheId, bulkKey, bulkValue);
        }

        bulkOperationResponseDecoder.wrapRequestId(requestIdView);
        bulkCacheOpsResult.requestId().wrapRequestId(requestIdView, 0, requestIdView.capacity());
    }
}
