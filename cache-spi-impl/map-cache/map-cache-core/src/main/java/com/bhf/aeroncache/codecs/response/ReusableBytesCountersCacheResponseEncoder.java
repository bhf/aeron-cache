package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.apache.logging.log4j.util.Strings;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class ReusableBytesCountersCacheResponseEncoder implements CountersCacheResponseEncoder<ReusableBytes, ReusableBytes, ReusableLong> {

    private static final int RESPONSE_BATCH_SIZE = 100;

    /**
     * Streams the content hash across a get-all response, fed every entry in canonical (sorted-key)
     * order. NoOp for now; swap for a real streaming hasher matching the one wired into the caches.
     */
    private final StreamingHasher<String> batchHasher = new NoOpStreamingHasher<>();

    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final CreateCounterCacheResponseEncoder cacheCreatedEncoder = new CreateCounterCacheResponseEncoder();
    private final AddCounterResponseEncoder entryCreatedEncoder = new AddCounterResponseEncoder();
    private final CounterCacheEntryResultEncoder cacheEntryResultEncoder = new CounterCacheEntryResultEncoder();
    private final AllCounterCacheEntriesResultEncoder allCacheEntriesResultEncoder = new AllCounterCacheEntriesResultEncoder();
    private final RemoveCounterResponseEncoder entryRemovedEncoder = new RemoveCounterResponseEncoder();
    private final CounterItemRemovalCancelledEncoder itemRemovalCancelledEncoder = new CounterItemRemovalCancelledEncoder();
    private final ClearCounterCacheResponseEncoder cacheClearedEncoder = new ClearCounterCacheResponseEncoder();
    private final DeleteCounterCacheResponseEncoder cacheDeletedEncoder = new DeleteCounterCacheResponseEncoder();
    private final CounterCacheSubscriptionResponseEncoder cacheSubscriptionResponseEncoder = new CounterCacheSubscriptionResponseEncoder();
    private final CounterCacheUnsubscribeResponseEncoder cacheUnsubscribeResponseEncoder = new CounterCacheUnsubscribeResponseEncoder();

    private final CounterCacheEntryUpdateEncoder entryUpdateEncoder = new CounterCacheEntryUpdateEncoder();
    private final IncrementCounterResponseEncoder incrementEncoder = new IncrementCounterResponseEncoder();
    private final DecrementCounterResponseEncoder decrementEncoder = new DecrementCounterResponseEncoder();
    private final SetCounterResponseEncoder setEncoder = new SetCounterResponseEncoder();
    private final AllCounterCacheStatsResultEncoder cacheStatsResultEncoder = new AllCounterCacheStatsResultEncoder();
    private final CounterCacheHashResultEncoder cacheHashResultEncoder = new CounterCacheHashResultEncoder();


    @Override
    public <VT extends Reusable> int encodePatchValueResult(ReusableBytes cacheId, PatchValueResult<ReusableBytes, ReusableBytes, VT> patchValueResult, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Patch value is not supported for counter caches");
    }

    @Override
    public int encodeIncrementResult(ReusableBytes cacheId, IncrementCounterResult<ReusableBytes, ReusableBytes> result, MutableDirectBuffer egressBuffer) {
        incrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        incrementEncoder.cacheId(cacheId.asString());
        incrementEncoder.requestId(result.getRequestId());
        incrementEncoder.counterId(result.getKey().asString());
        return incrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeIncrementResult(ReusableBytes cacheId, IncrementCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        incrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        incrementEncoder.cacheId(cacheId.asString());
        incrementEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        incrementEncoder.counterId(result.getKey().asString());
        return incrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDecrementResult(ReusableBytes cacheId, DecrementCounterResult<ReusableBytes, ReusableBytes> result, MutableDirectBuffer egressBuffer) {
        decrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        decrementEncoder.cacheId(cacheId.asString());
        decrementEncoder.requestId(result.getRequestId());
        decrementEncoder.counterId(result.getKey().asString());
        return decrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDecrementResult(ReusableBytes cacheId, DecrementCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        decrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        decrementEncoder.cacheId(cacheId.asString());
        decrementEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        decrementEncoder.counterId(result.getKey().asString());
        return decrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeSetCounterResult(ReusableBytes cacheId, SetCounterResult<ReusableBytes, ReusableBytes> result, MutableDirectBuffer egressBuffer) {
        setEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        setEncoder.cacheId(cacheId.asString());
        setEncoder.requestId(result.getRequestId());
        setEncoder.counterId(result.getKey().asString());
        return setEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeSetCounterResult(ReusableBytes cacheId, SetCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        setEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        setEncoder.cacheId(cacheId.asString());
        setEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        setEncoder.counterId(result.getKey().asString());
        return setEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCreationResult(ReusableBytes cacheId, CreateCacheResult<ReusableBytes> cacheCreationResult, MutableDirectBuffer egressBuffer) {
        cacheCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheCreatedEncoder
                .status(getOperationStatus(cacheCreationResult.getStatus()))
                .cacheId(cacheId.asString())
                .requestId(cacheCreationResult.getRequestId());
        return cacheCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCreationResult(ReusableBytes cacheId, CreateCacheResult<ReusableBytes> cacheCreationResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheCreatedEncoder
                .status(getOperationStatus(cacheCreationResult.getStatus()))
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryCreatedEncoder
                .status(getOperationStatus(addCacheEntryResult.getStatus()))
                .cacheId(cacheId.asString())
                .requestId(addCacheEntryResult.getRequestId())
                .counterId(key.asString());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryCreatedEncoder
                .status(getOperationStatus(addCacheEntryResult.getStatus()))
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity())
                .counterId(key.asString());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.value((Long) value.value());
        entryUpdateEncoder.eventType(UpdateEventType.ADD_ITEM);
        entryUpdateEncoder.cacheId(addCacheEntryResult.getCacheId().asString())
                .key(key.asString())
                .requestId(addCacheEntryResult.getRequestId());

        return entryUpdateEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.value((Long) value.value());
        entryUpdateEncoder.eventType(UpdateEventType.ADD_ITEM);
        entryUpdateEncoder.cacheId(addCacheEntryResult.getCacheId().asString())
                .key(key.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return entryUpdateEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeCacheEntryResult(ReusableBytes cacheId, GetCacheEntryResult<ReusableBytes, ReusableBytes, VT> getCacheEntryResult, MutableDirectBuffer egressBuffer) {
        cacheEntryResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryResultEncoder.status(getOperationStatus(getCacheEntryResult.getStatus()));

        if (getCacheEntryResult.getStatus() == CacheOperationStatus.SUCCESS && getCacheEntryResult.getEntryValue() != null) {
            ReusableLong v = (ReusableLong) getCacheEntryResult.getEntryValue();
            cacheEntryResultEncoder.counterValue(v.value());
        } else {
            cacheEntryResultEncoder.counterValue(0L);
        }

        cacheEntryResultEncoder.cacheId(cacheId.asString());
        cacheEntryResultEncoder.key(getCacheEntryResult.getEntryKey().asString());
        cacheEntryResultEncoder.requestId(getCacheEntryResult.getRequestId());
        return cacheEntryResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeCacheEntryResult(ReusableBytes cacheId, GetCacheEntryResult<ReusableBytes, ReusableBytes, VT> getCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheEntryResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryResultEncoder.status(getOperationStatus(getCacheEntryResult.getStatus()));

        if (getCacheEntryResult.getStatus() == CacheOperationStatus.SUCCESS && getCacheEntryResult.getEntryValue() != null) {
            ReusableLong v = (ReusableLong) getCacheEntryResult.getEntryValue();
            cacheEntryResultEncoder.counterValue(v.value());
        } else {
            cacheEntryResultEncoder.counterValue(0L);
        }

        cacheEntryResultEncoder.cacheId(cacheId.asString());
        cacheEntryResultEncoder.key(getCacheEntryResult.getEntryKey().asString());
        cacheEntryResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheEntryResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> void encodeAllCacheEntriesResult(ReusableBytes cacheId, GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, VT> getAllCacheEntriesResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        var values = getAllCacheEntriesResult.getValues();
        var entries = values == null ? new ArrayList<Map.Entry<ReusableBytes, VT>>() : new ArrayList<>(values.entrySet());
        // Canonical (sorted-key) order so the streamed running hash is deterministic and matches the
        // counter cache's content hash and a near cache holding the same entries.
        entries.sort(Comparator.comparing(e -> e.getKey().toString()));
        var status = getOperationStatus(getAllCacheEntriesResult.getStatus());
        var requestId = getAllCacheEntriesResult.getRequestId();
        var cacheIdValue = cacheId.asString();
        boolean isResultEob = getAllCacheEntriesResult.isEndOfBatch();
        long finalHash = getAllCacheEntriesResult.getHash();
        int totalSize = entries.size();

        batchHasher.reset();

        if (totalSize == 0) {
            encodeEntriesBatch(egressBuffer, consumer, status, isResultEob, isResultEob ? finalHash : batchHasher.getHash(),
                    requestId, cacheIdValue, entries, 0, 0);
            return;
        }

        for (int i = 0; i < totalSize; i += RESPONSE_BATCH_SIZE) {
            int currentBatchSize = Math.min(RESPONSE_BATCH_SIZE, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;
            for (int j = 0; j < currentBatchSize; j++) {
                var entry = entries.get(i + j);
                batchHasher.addToHash(entry.getKey().toString())
                        .addToHash(String.valueOf(((ReusableLong) entry.getValue()).value()));
            }
            boolean frameEob = isLastBatch && isResultEob;
            long frameHash = frameEob ? finalHash : batchHasher.getHash();
            encodeEntriesBatch(egressBuffer, consumer, status, frameEob, frameHash, requestId, cacheIdValue, entries, i, currentBatchSize);
        }
    }

    private <VT extends Reusable> void encodeEntriesBatch(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status,
                                                          boolean endOfBatch, long hash, String requestId, String cacheId,
                                                          List<Map.Entry<ReusableBytes, VT>> entries, int fromIndex, int count) {
        allCacheEntriesResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        allCacheEntriesResultEncoder.status(status);
        allCacheEntriesResultEncoder.endOfBatch(endOfBatch ? BooleanType.T : BooleanType.F);
        allCacheEntriesResultEncoder.hash(hash);

        AllCounterCacheEntriesResultEncoder.ItemsEncoder entriesEncoder = allCacheEntriesResultEncoder.itemsCount(count);
        for (int j = 0; j < count; j++) {
            var entry = entries.get(fromIndex + j);
            entriesEncoder.next();
            entriesEncoder.counterValue(((ReusableLong) entry.getValue()).value());
            entriesEncoder.key(entry.getKey().asString());
        }

        allCacheEntriesResultEncoder.requestId(requestId);
        allCacheEntriesResultEncoder.cacheId(cacheId);

        int length = allCacheEntriesResultEncoder.encodedLength() + headerEncoder.encodedLength();
        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    @Override
    public int encodeRemoveCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryRemovedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryRemovedEncoder
                .counterValue(0)
                .status(getOperationStatus(removeCacheEntryResult.getStatus()))
                .cacheId(cacheId.asString())
                .requestId(removeCacheEntryResult.getRequestId())
                .counterId(key.asString());
        return entryRemovedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryRemovedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryRemovedEncoder
                .counterValue(0)
                .status(getOperationStatus(removeCacheEntryResult.getStatus()))
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity())
                .counterId(key.asString());
        return entryRemovedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeItemRemovalCancelled(ReusableBytes cacheId, ReusableBytes key, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult, MutableDirectBuffer egressBuffer) {
        itemRemovalCancelledEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        itemRemovalCancelledEncoder
                .status(getOperationStatus(cancelItemRemovalResult.getStatus()))
                .cacheId(cacheId.asString())
                .key(key.asString())
                .requestId(cancelItemRemovalResult.getRequestId());

        return itemRemovalCancelledEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeItemRemovalCancelled(ReusableBytes cacheId, ReusableBytes key, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        itemRemovalCancelledEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        itemRemovalCancelledEncoder
                .status(getOperationStatus(cancelItemRemovalResult.getStatus()))
                .cacheId(cacheId.asString())
                .key(key.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return itemRemovalCancelledEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCleared(ReusableBytes cacheId, ClearCacheResult<ReusableBytes> clearCacheResult, MutableDirectBuffer egressBuffer) {
        cacheClearedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheClearedEncoder
                .status(getOperationStatus(clearCacheResult.getStatus()))
                .cacheId(cacheId.asString())
                .requestId(clearCacheResult.getRequestId());
        return cacheClearedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCleared(ReusableBytes cacheId, ClearCacheResult<ReusableBytes> clearCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheClearedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheClearedEncoder
                .status(getOperationStatus(clearCacheResult.getStatus()))
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheClearedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(ReusableBytes cacheId, DeleteCacheResult<ReusableBytes> deleteCacheResult, MutableDirectBuffer egressBuffer) {
        cacheDeletedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheDeletedEncoder
                .status(getOperationStatus(deleteCacheResult.getStatus()))
                .cacheId(cacheId.asString())
                .requestId(deleteCacheResult.getRequestId());
        return cacheDeletedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(ReusableBytes cacheId, DeleteCacheResult<ReusableBytes> deleteCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheDeletedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheDeletedEncoder
                .status(getOperationStatus(deleteCacheResult.getStatus()))
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheDeletedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheStatsResult(CacheStatsResult<ReusableBytes> cacheStatsResult, MutableDirectBuffer egressBuffer) {
        cacheStatsResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheStatsResultEncoder.status(com.bhf.aeroncache.messages.OperationStatus.SUCCESS);

        var values = cacheStatsResult.getStats();
        int size = values.size();
        var itemsEncoder = cacheStatsResultEncoder.statsCount(size);
        values.forEach(v -> {
            itemsEncoder.next();
            itemsEncoder.added(v.addedCount);
            itemsEncoder.removed(v.removedCount);
            itemsEncoder.cleared(v.clearedCount);
            itemsEncoder.size(v.size);
            itemsEncoder.cacheId(v.getCacheId().asString());
        });

        cacheStatsResultEncoder.requestId(cacheStatsResult.getRequestId());

        return cacheStatsResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheStatsResult(CacheStatsResult<ReusableBytes> cacheStatsResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheStatsResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheStatsResultEncoder.status(com.bhf.aeroncache.messages.OperationStatus.SUCCESS);

        var values = cacheStatsResult.getStats();
        int size = values.size();
        var itemsEncoder = cacheStatsResultEncoder.statsCount(size);
        values.forEach(v -> {
            itemsEncoder.next();
            itemsEncoder.added(v.addedCount);
            itemsEncoder.removed(v.removedCount);
            itemsEncoder.cleared(v.clearedCount);
            itemsEncoder.size(v.size);
            itemsEncoder.cacheId(v.getCacheId().asString());
        });

        cacheStatsResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheStatsResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> void encodeCacheSubscriptionResult(CacheSubscriptionResult<ReusableBytes, ReusableBytes, VT> subscriptionRequestResult, MutableDirectBuffer egressBuffer, Comparator<ReusableBytes> keyComparator, HydratingPublicationConsumer consumer) {
        var entries = subscriptionRequestResult.entries;
        var cacheId = subscriptionRequestResult.getCacheId().asString();
        var requestId = subscriptionRequestResult.getRequestId();
        var status = getOperationStatus(subscriptionRequestResult.getStatus());
        boolean isResultEob = subscriptionRequestResult.isEob();

        if (entries == null || entries.isEmpty()) {
            encodeNonHydratingCacheSubscriptionResult(egressBuffer, consumer, status, isResultEob, cacheId, requestId);
            return;
        }

        var sortedKeys = entries.keySet().stream().sorted(keyComparator).toList();
        int totalSize = sortedKeys.size();
        int batchSize = 100;
        int lastEncodedLength = 0;

        for (int i = 0; i < totalSize; i += batchSize) {
            int currentBatchSize = Math.min(batchSize, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;

            cacheSubscriptionResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
            cacheSubscriptionResponseEncoder.status(status);

            cacheSubscriptionResponseEncoder.isEob((isLastBatch && isResultEob) ? BooleanType.T : BooleanType.F);

            var itemsEncoder = cacheSubscriptionResponseEncoder.itemsCount(currentBatchSize);

            for (int j = 0; j < currentBatchSize; j++) {
                var rsKey = sortedKeys.get(i + j);
                var itemKey = rsKey.asString();
                var itemValue = entries.get(rsKey);
                ReusableLong v = (ReusableLong) itemValue;
                itemsEncoder.next();
                itemsEncoder.counterValue(v.value())
                        .counterId(itemKey)
                        .cacheId(cacheId);
            }

            cacheSubscriptionResponseEncoder.cacheId(cacheId)
                    .requestId(requestId);

            lastEncodedLength = cacheSubscriptionResponseEncoder.encodedLength() + headerEncoder.encodedLength();

            consumer.setBuffer(egressBuffer);
            consumer.setLength(lastEncodedLength);
            consumer.accept(egressBuffer);
        }
    }

    private void encodeNonHydratingCacheSubscriptionResult(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status, boolean isResultEob, String cacheId, String requestId) {
        cacheSubscriptionResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);

        cacheSubscriptionResponseEncoder.status(status)
                .isEob(isResultEob ? BooleanType.T : BooleanType.F)
                .itemsCount(0);

        cacheSubscriptionResponseEncoder.cacheId(cacheId).requestId(requestId);

        int length = cacheSubscriptionResponseEncoder.encodedLength() + headerEncoder.encodedLength();

        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    @Override
    public int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<ReusableBytes> unsubscribeResponse, MutableDirectBuffer egressBuffer) {
        cacheUnsubscribeResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheUnsubscribeResponseEncoder
                .status(getOperationStatus(unsubscribeResponse.getStatus()))
                .cacheId(unsubscribeResponse.getCacheId().asString())
                .requestId(unsubscribeResponse.getRequestId());
        return cacheUnsubscribeResponseEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<ReusableBytes> unsubscribeResponse, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheUnsubscribeResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheUnsubscribeResponseEncoder
                .status(getOperationStatus(unsubscribeResponse.getStatus()))
                .cacheId(unsubscribeResponse.getCacheId().asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheUnsubscribeResponseEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public void encodeBulkOpsResponse(BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableLong> bulkCacheOpsResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        // Bulk responses are always encoded via the regular-cache encoder; counter bulk ops are folded into
        // that single response, so there is nothing to encode here.
    }


    private com.bhf.aeroncache.messages.OperationStatus getOperationStatus(com.bhf.aeroncache.models.results.CacheOperationStatus status) {
        if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.SUCCESS) {
            return com.bhf.aeroncache.messages.OperationStatus.SUCCESS;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.ERROR) {
            return com.bhf.aeroncache.messages.OperationStatus.ERROR;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.UNKNOWN_KEY) {
            return com.bhf.aeroncache.messages.OperationStatus.UNKNOWN_KEY;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.UNKNOWN_CACHE) {
            return com.bhf.aeroncache.messages.OperationStatus.UNKNOWN_CACHE;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.CACHE_EXISTS) {
            return com.bhf.aeroncache.messages.OperationStatus.CACHE_EXISTS;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
            return com.bhf.aeroncache.messages.OperationStatus.DUPLICATE_SUBSCRIPTION;
        } else if (status == com.bhf.aeroncache.models.results.CacheOperationStatus.UNKNOWN_SUBSCRIPTION) {
            return com.bhf.aeroncache.messages.OperationStatus.UNKNOWN_SUBSCRIPTION;
        }
        return com.bhf.aeroncache.messages.OperationStatus.ERROR;
    }

    @Override
    public int encodeCacheHashResult(ReusableBytes cacheId, GetCacheHashResult<ReusableBytes> getCacheHashResult, MutableDirectBuffer egressBuffer) {
        cacheHashResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheHashResultEncoder
                .status(getOperationStatus(getCacheHashResult.getStatus()))
                .hash(getCacheHashResult.getHash())
                .cacheId(cacheId.asString())
                .requestId(getCacheHashResult.getRequestId());
        return cacheHashResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheHashResult(ReusableBytes cacheId, GetCacheHashResult<ReusableBytes> getCacheHashResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheHashResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheHashResultEncoder
                .status(getOperationStatus(getCacheHashResult.getStatus()))
                .hash(getCacheHashResult.getHash())
                .cacheId(cacheId.asString())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheHashResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    private final AllTimersResultEncoder allTimersResultEncoder = new AllTimersResultEncoder();

    @Override
    public void encodeAllTimersResult(AllTimersResult<ReusableBytes, ReusableBytes> allTimersResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        var timers = allTimersResult.getTimers();
        var status = getOperationStatus(allTimersResult.getOperationStatus());
        var requestId = allTimersResult.getRequestId();
        boolean isResultEob = allTimersResult.isEndOfBatch();
        int totalSize = timers.size();
        int batchSize = 100;

        if (totalSize == 0) {
            encodeTimersBatch(egressBuffer, consumer, status, isResultEob, requestId, timers, 0, 0);
            return;
        }

        for (int i = 0; i < totalSize; i += batchSize) {
            int currentBatchSize = Math.min(batchSize, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;
            encodeTimersBatch(egressBuffer, consumer, status, isLastBatch && isResultEob, requestId, timers, i, currentBatchSize);
        }
    }

    private void encodeTimersBatch(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status,
                                   boolean endOfBatch, String requestId, java.util.List<com.bhf.aeroncache.models.results.TimerDetails<ReusableBytes, ReusableBytes>> timers,
                                   int fromIndex, int count) {
        allTimersResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        allTimersResultEncoder.status(status);
        allTimersResultEncoder.endOfBatch(endOfBatch ? BooleanType.T : BooleanType.F);

        var itemsEncoder = allTimersResultEncoder.timersCount(count);
        for (int j = 0; j < count; j++) {
            var t = timers.get(fromIndex + j);
            itemsEncoder.next();
            itemsEncoder.timerType(getTimerType(t.timerType));
            itemsEncoder.deadline(t.deadline);
            itemsEncoder.cacheId(t.getCacheId().asString());
            itemsEncoder.key(t.getKey().asString());
        }

        allTimersResultEncoder.requestId(requestId);

        int length = allTimersResultEncoder.encodedLength() + headerEncoder.encodedLength();
        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    private static com.bhf.aeroncache.messages.TimerType getTimerType(com.bhf.aeroncache.models.results.TimerType timerType) {
        return timerType == com.bhf.aeroncache.models.results.TimerType.COUNTER
                ? com.bhf.aeroncache.messages.TimerType.COUNTER
                : com.bhf.aeroncache.messages.TimerType.CACHE;
    }
}
