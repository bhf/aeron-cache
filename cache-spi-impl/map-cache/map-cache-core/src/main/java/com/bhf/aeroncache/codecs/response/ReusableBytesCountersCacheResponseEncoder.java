package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.integrity.EntryHasher;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.InPlaceSort;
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
    private final EntryHasher batchHasher = new EntryHasher(new NoOpStreamingHasher<>());
    // Reused by every result, so holds references to the last one's keys until the next.
    private final ArrayList<ReusableBytes> sortedKeys = new ArrayList<>();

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
        incrementEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        incrementEncoder.requestId(result.getRequestId());
        incrementEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return incrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeIncrementResult(ReusableBytes cacheId, IncrementCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        incrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        incrementEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        incrementEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        incrementEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return incrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDecrementResult(ReusableBytes cacheId, DecrementCounterResult<ReusableBytes, ReusableBytes> result, MutableDirectBuffer egressBuffer) {
        decrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        decrementEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        decrementEncoder.requestId(result.getRequestId());
        decrementEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return decrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDecrementResult(ReusableBytes cacheId, DecrementCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        decrementEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        decrementEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        decrementEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        decrementEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return decrementEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeSetCounterResult(ReusableBytes cacheId, SetCounterResult<ReusableBytes, ReusableBytes> result, MutableDirectBuffer egressBuffer) {
        setEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        setEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        setEncoder.requestId(result.getRequestId());
        setEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return setEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeSetCounterResult(ReusableBytes cacheId, SetCounterResult<ReusableBytes, ReusableBytes> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        setEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder)
                .counterValue(result.getCounterValue())
                .status(getOperationStatus(result.getStatus()));
        setEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        setEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        setEncoder.putCounterId(result.getKey().buffer(), result.getKey().byteOffset(), result.getKey().length());
        return setEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCreationResult(ReusableBytes cacheId, CreateCacheResult<ReusableBytes> cacheCreationResult, MutableDirectBuffer egressBuffer) {
        cacheCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheCreatedEncoder
                .status(getOperationStatus(cacheCreationResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(cacheCreationResult.getRequestId());
        return cacheCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCreationResult(ReusableBytes cacheId, CreateCacheResult<ReusableBytes> cacheCreationResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheCreatedEncoder
                .status(getOperationStatus(cacheCreationResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryCreatedEncoder
                .status(getOperationStatus(addCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(addCacheEntryResult.getRequestId())
                .putCounterId(key.buffer(), key.byteOffset(), key.length());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryCreatedEncoder
                .status(getOperationStatus(addCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity())
                .putCounterId(key.buffer(), key.byteOffset(), key.length());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.value((Long) value.value());
        entryUpdateEncoder.eventType(UpdateEventType.ADD_ITEM);
        entryUpdateEncoder.putCacheId(addCacheEntryResult.getCacheId().buffer(), addCacheEntryResult.getCacheId().byteOffset(), addCacheEntryResult.getCacheId().length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .requestId(addCacheEntryResult.getRequestId());

        return entryUpdateEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.value((Long) value.value());
        entryUpdateEncoder.eventType(UpdateEventType.ADD_ITEM);
        entryUpdateEncoder.putCacheId(addCacheEntryResult.getCacheId().buffer(), addCacheEntryResult.getCacheId().byteOffset(), addCacheEntryResult.getCacheId().length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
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

        cacheEntryResultEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        cacheEntryResultEncoder.putKey(getCacheEntryResult.getEntryKey().buffer(), getCacheEntryResult.getEntryKey().byteOffset(), getCacheEntryResult.getEntryKey().length());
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

        cacheEntryResultEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
        cacheEntryResultEncoder.putKey(getCacheEntryResult.getEntryKey().buffer(), getCacheEntryResult.getEntryKey().byteOffset(), getCacheEntryResult.getEntryKey().length());
        cacheEntryResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheEntryResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> void encodeAllCacheEntriesResult(ReusableBytes cacheId, GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, VT> getAllCacheEntriesResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        Map<ReusableBytes, VT> values = getAllCacheEntriesResult.getValues() == null ? Map.of() : getAllCacheEntriesResult.getValues();
        // Canonical (sorted-key) order so the streamed running hash is deterministic and matches the
        // counter cache's content hash and a near cache holding the same entries.
        var keys = sortedKeys(values, ReusableBytes.TEXT_ORDER);
        var status = getOperationStatus(getAllCacheEntriesResult.getStatus());
        var requestId = getAllCacheEntriesResult.requestId().asBytes();
        boolean isResultEob = getAllCacheEntriesResult.isEndOfBatch();
        long finalHash = getAllCacheEntriesResult.getHash();
        int totalSize = keys.size();

        batchHasher.reset();

        if (totalSize == 0) {
            encodeEntriesBatch(egressBuffer, consumer, status, isResultEob, isResultEob ? finalHash : batchHasher.getHash(),
                    requestId, cacheId, keys, values, 0, 0);
            return;
        }

        for (int i = 0; i < totalSize; i += RESPONSE_BATCH_SIZE) {
            int currentBatchSize = Math.min(RESPONSE_BATCH_SIZE, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;
            for (int j = 0; j < currentBatchSize; j++) {
                var key = keys.get(i + j);
                batchHasher.addEntry(key, values.get(key));
            }
            boolean frameEob = isLastBatch && isResultEob;
            long frameHash = frameEob ? finalHash : batchHasher.getHash();
            encodeEntriesBatch(egressBuffer, consumer, status, frameEob, frameHash, requestId, cacheId, keys, values, i, currentBatchSize);
        }
    }

    /** A result's keys in canonical (sorted) order. Valid until the next call. */
    private List<ReusableBytes> sortedKeys(Map<ReusableBytes, ?> entries, Comparator<ReusableBytes> order) {
        sortedKeys.clear();
        for (var key : entries.keySet()) {
            sortedKeys.add(key);
        }
        InPlaceSort.heapSort(sortedKeys, order);
        return sortedKeys;
    }

    private <VT extends Reusable> void encodeEntriesBatch(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status,
                                                          boolean endOfBatch, long hash, DirectBuffer requestId, ReusableBytes cacheId,
                                                          List<ReusableBytes> keys, Map<ReusableBytes, VT> values, int fromIndex, int count) {
        allCacheEntriesResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        allCacheEntriesResultEncoder.status(status);
        allCacheEntriesResultEncoder.endOfBatch(endOfBatch ? BooleanType.T : BooleanType.F);
        allCacheEntriesResultEncoder.hash(hash);

        AllCounterCacheEntriesResultEncoder.ItemsEncoder entriesEncoder = allCacheEntriesResultEncoder.itemsCount(count);
        for (int j = 0; j < count; j++) {
            var key = keys.get(fromIndex + j);
            entriesEncoder.next();
            entriesEncoder.counterValue(((ReusableLong) values.get(key)).longValue());
            entriesEncoder.putKey(key.buffer(), key.byteOffset(), key.length());
        }

        allCacheEntriesResultEncoder.putRequestId(requestId, 0, requestId.capacity());
        allCacheEntriesResultEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());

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
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(removeCacheEntryResult.getRequestId())
                .putCounterId(key.buffer(), key.byteOffset(), key.length());
        return entryRemovedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryRemovedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryRemovedEncoder
                .counterValue(0)
                .status(getOperationStatus(removeCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity())
                .putCounterId(key.buffer(), key.byteOffset(), key.length());
        return entryRemovedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeItemRemovalCancelled(ReusableBytes cacheId, ReusableBytes key, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult, MutableDirectBuffer egressBuffer) {
        itemRemovalCancelledEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        itemRemovalCancelledEncoder
                .status(getOperationStatus(cancelItemRemovalResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .requestId(cancelItemRemovalResult.getRequestId());

        return itemRemovalCancelledEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeItemRemovalCancelled(ReusableBytes cacheId, ReusableBytes key, CancelItemRemovalResult<ReusableBytes, ReusableBytes> cancelItemRemovalResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        itemRemovalCancelledEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        itemRemovalCancelledEncoder
                .status(getOperationStatus(cancelItemRemovalResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return itemRemovalCancelledEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCleared(ReusableBytes cacheId, ClearCacheResult<ReusableBytes> clearCacheResult, MutableDirectBuffer egressBuffer) {
        cacheClearedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheClearedEncoder
                .status(getOperationStatus(clearCacheResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(clearCacheResult.getRequestId());
        return cacheClearedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheCleared(ReusableBytes cacheId, ClearCacheResult<ReusableBytes> clearCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheClearedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheClearedEncoder
                .status(getOperationStatus(clearCacheResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheClearedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(ReusableBytes cacheId, DeleteCacheResult<ReusableBytes> deleteCacheResult, MutableDirectBuffer egressBuffer) {
        cacheDeletedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheDeletedEncoder
                .status(getOperationStatus(deleteCacheResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(deleteCacheResult.getRequestId());
        return cacheDeletedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(ReusableBytes cacheId, DeleteCacheResult<ReusableBytes> deleteCacheResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheDeletedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheDeletedEncoder
                .status(getOperationStatus(deleteCacheResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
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
            itemsEncoder.putCacheId(v.getCacheId().buffer(), v.getCacheId().byteOffset(), v.getCacheId().length());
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
            itemsEncoder.putCacheId(v.getCacheId().buffer(), v.getCacheId().byteOffset(), v.getCacheId().length());
        });

        cacheStatsResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheStatsResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> void encodeCacheSubscriptionResult(CacheSubscriptionResult<ReusableBytes, ReusableBytes, VT> subscriptionRequestResult, MutableDirectBuffer egressBuffer, Comparator<ReusableBytes> keyComparator, HydratingPublicationConsumer consumer) {
        var entries = subscriptionRequestResult.entries;
        var cacheId = subscriptionRequestResult.getCacheId();
        var requestId = subscriptionRequestResult.requestId().asBytes();
        var status = getOperationStatus(subscriptionRequestResult.getStatus());
        boolean isResultEob = subscriptionRequestResult.isEob();

        if (entries == null || entries.isEmpty()) {
            encodeNonHydratingCacheSubscriptionResult(egressBuffer, consumer, status, isResultEob, cacheId, requestId);
            return;
        }

        var sortedKeys = sortedKeys(entries, keyComparator);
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
                var itemValue = entries.get(rsKey);
                ReusableLong v = (ReusableLong) itemValue;
                itemsEncoder.next();
                itemsEncoder.counterValue(v.longValue())
                        .putCounterId(rsKey.buffer(), rsKey.byteOffset(), rsKey.length())
                        .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
            }

            cacheSubscriptionResponseEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                    .putRequestId(requestId, 0, requestId.capacity());

            lastEncodedLength = cacheSubscriptionResponseEncoder.encodedLength() + headerEncoder.encodedLength();

            consumer.setBuffer(egressBuffer);
            consumer.setLength(lastEncodedLength);
            consumer.accept(egressBuffer);
        }
    }

    private void encodeNonHydratingCacheSubscriptionResult(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status, boolean isResultEob, ReusableBytes cacheId, DirectBuffer requestId) {
        cacheSubscriptionResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);

        cacheSubscriptionResponseEncoder.status(status)
                .isEob(isResultEob ? BooleanType.T : BooleanType.F)
                .itemsCount(0);

        cacheSubscriptionResponseEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length()).putRequestId(requestId, 0, requestId.capacity());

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
                .putCacheId(unsubscribeResponse.getCacheId().buffer(), unsubscribeResponse.getCacheId().byteOffset(), unsubscribeResponse.getCacheId().length())
                .requestId(unsubscribeResponse.getRequestId());
        return cacheUnsubscribeResponseEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<ReusableBytes> unsubscribeResponse, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheUnsubscribeResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheUnsubscribeResponseEncoder
                .status(getOperationStatus(unsubscribeResponse.getStatus()))
                .putCacheId(unsubscribeResponse.getCacheId().buffer(), unsubscribeResponse.getCacheId().byteOffset(), unsubscribeResponse.getCacheId().length())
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
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(getCacheHashResult.getRequestId());
        return cacheHashResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheHashResult(ReusableBytes cacheId, GetCacheHashResult<ReusableBytes> getCacheHashResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        cacheHashResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheHashResultEncoder
                .status(getOperationStatus(getCacheHashResult.getStatus()))
                .hash(getCacheHashResult.getHash())
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());
        return cacheHashResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    private final AllTimersResultEncoder allTimersResultEncoder = new AllTimersResultEncoder();

    @Override
    public void encodeAllTimersResult(AllTimersResult<ReusableBytes, ReusableBytes> allTimersResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        var timers = allTimersResult.getTimers();
        var status = getOperationStatus(allTimersResult.getOperationStatus());
        var requestId = allTimersResult.requestId().asBytes();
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
                                   boolean endOfBatch, DirectBuffer requestId, java.util.List<com.bhf.aeroncache.models.results.TimerDetails<ReusableBytes, ReusableBytes>> timers,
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
            itemsEncoder.putCacheId(t.getCacheId().buffer(), t.getCacheId().byteOffset(), t.getCacheId().length());
            itemsEncoder.putKey(t.getKey().buffer(), t.getKey().byteOffset(), t.getKey().length());
        }

        allTimersResultEncoder.putRequestId(requestId, 0, requestId.capacity());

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
