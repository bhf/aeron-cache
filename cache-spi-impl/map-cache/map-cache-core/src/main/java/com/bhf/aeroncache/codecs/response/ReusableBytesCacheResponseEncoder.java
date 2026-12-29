package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.integrity.EntryHasher;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.InPlaceSort;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Buffer-backed counterpart to {@link ReusableStringCacheResponseEncoder}.
 *
 * <p>The wire format is unchanged. Cache-id, key and value var-data are written straight from the
 * backing {@link ReusableBytes} buffers via the SBE {@code put*} methods, avoiding the
 * {@code String}/{@code toString()} round-trip the String encoder performs. RequestId remains a
 * {@code String} because results carry it as one.</p>
 */
public class ReusableBytesCacheResponseEncoder implements CacheResponseEncoder<ReusableBytes, ReusableBytes, ReusableBytes> {

    private static final int RESPONSE_BATCH_SIZE = 10;

    /**
     * Streams the content hash across a get-all response: reset once, fed every entry in canonical
     * (sorted-key) order. NoOp for now; swap for a real streaming hasher to turn content hashing on.
     */
    private final EntryHasher batchHasher = new EntryHasher(new NoOpStreamingHasher<>());
    // Reused by every result, so holds references to the last one's keys until the next.
    private final ArrayList<ReusableBytes> sortedKeys = new ArrayList<>();

    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final CacheCreatedEncoder cacheCreatedEncoder = new CacheCreatedEncoder();
    private final CacheEntryCreatedEncoder entryCreatedEncoder = new CacheEntryCreatedEncoder();
    private final CacheEntryUpdateEncoder entryUpdateEncoder = new CacheEntryUpdateEncoder();
    private final CacheEntryResultEncoder cacheEntryResultEncoder = new CacheEntryResultEncoder();
    private final CacheEntryPatchedEncoder cacheEntryPatchedEncoder = new CacheEntryPatchedEncoder();
    private final AllCacheEntriesResultEncoder allCacheEntriesResultEncoder = new AllCacheEntriesResultEncoder();
    private final CacheEntryRemovedEncoder entryRemovedEncoder = new CacheEntryRemovedEncoder();
    private final CacheItemRemovalCancelledEncoder itemRemovalCancelledEncoder = new CacheItemRemovalCancelledEncoder();
    private final CacheClearedEncoder cacheClearedEncoder = new CacheClearedEncoder();
    private final CacheDeletedEncoder cacheDeletedEncoder = new CacheDeletedEncoder();
    private final AllCacheStatsResultEncoder cacheStatsResultEncoder = new AllCacheStatsResultEncoder();
    private final CacheHashResultEncoder cacheHashResultEncoder = new CacheHashResultEncoder();
    private final AllTimersResultEncoder allTimersResultEncoder = new AllTimersResultEncoder();
    private final CacheSubscriptionResponseEncoder cacheSubscriptionResponseEncoder = new CacheSubscriptionResponseEncoder();
    private final CacheUnsubscribeResponseEncoder cacheUnsubscribeResponseEncoder = new CacheUnsubscribeResponseEncoder();
    private final BulkOperationResponseEncoder bulkOperationResponseEncoder = new BulkOperationResponseEncoder();

    private static ReusableBytes asBytes(Reusable<?> reusable) {
        return (ReusableBytes) reusable;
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
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .requestId(addCacheEntryResult.getRequestId());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryCreatedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryCreatedEncoder
                .status(getOperationStatus(addCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return entryCreatedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        return encodeEntryUpdate(key, value, addCacheEntryResult, UpdateEventType.ADD_ITEM, egressBuffer);
    }

    @Override
    public <VT extends Reusable> int encodeEntryUpdated(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        return encodeEntryUpdate(key, value, addCacheEntryResult, UpdateEventType.ADD_ITEM, requestIdView, egressBuffer);
    }

    @Override
    public <VT extends Reusable> int encodeEntryPatched(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, MutableDirectBuffer egressBuffer) {
        return encodeEntryUpdate(key, value, addCacheEntryResult, UpdateEventType.PATCH_ITEM, egressBuffer);
    }

    @Override
    public <VT extends Reusable> int encodeEntryPatched(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        return encodeEntryUpdate(key, value, addCacheEntryResult, UpdateEventType.PATCH_ITEM, requestIdView, egressBuffer);
    }

    private <VT extends Reusable> int encodeEntryUpdate(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, UpdateEventType eventType, MutableDirectBuffer egressBuffer) {
        var cacheId = asBytes(addCacheEntryResult.getCacheId());
        var valueBytes = asBytes(value);
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.eventType(eventType);
        entryUpdateEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .putValue(valueBytes.buffer(), valueBytes.byteOffset(), valueBytes.length())
                .requestId(addCacheEntryResult.getRequestId());

        return entryUpdateEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    private <VT extends Reusable> int encodeEntryUpdate(ReusableBytes key, VT value, AddCacheEntryResult<ReusableBytes, ReusableBytes> addCacheEntryResult, UpdateEventType eventType, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        var cacheId = asBytes(addCacheEntryResult.getCacheId());
        var valueBytes = asBytes(value);
        entryUpdateEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryUpdateEncoder.eventType(eventType);
        entryUpdateEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .putValue(valueBytes.buffer(), valueBytes.byteOffset(), valueBytes.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return entryUpdateEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeCacheEntryResult(ReusableBytes cacheId, GetCacheEntryResult<ReusableBytes, ReusableBytes, VT> getCacheEntryResult, MutableDirectBuffer egressBuffer) {
        var key = getCacheEntryResult.getEntryKey();
        cacheEntryResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryResultEncoder
                .status(getOperationStatus(getCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length());

        if (getCacheEntryResult.getEntryValue() != null) {
            var valueBytes = asBytes(getCacheEntryResult.getEntryValue());
            cacheEntryResultEncoder.putValue(valueBytes.buffer(), valueBytes.byteOffset(), valueBytes.length());
        } else {
            cacheEntryResultEncoder.value("");
        }

        cacheEntryResultEncoder.requestId(getCacheEntryResult.getRequestId());

        return cacheEntryResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodeCacheEntryResult(ReusableBytes cacheId, GetCacheEntryResult<ReusableBytes, ReusableBytes, VT> getCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        var key = getCacheEntryResult.getEntryKey();
        cacheEntryResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryResultEncoder
                .status(getOperationStatus(getCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length());

        if (getCacheEntryResult.getEntryValue() != null) {
            var valueBytes = asBytes(getCacheEntryResult.getEntryValue());
            cacheEntryResultEncoder.putValue(valueBytes.buffer(), valueBytes.byteOffset(), valueBytes.length());
        } else {
            cacheEntryResultEncoder.value("");
        }

        cacheEntryResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheEntryResultEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodePatchValueResult(ReusableBytes cacheId, PatchValueResult<ReusableBytes, ReusableBytes, VT> patchValueResult, MutableDirectBuffer egressBuffer) {
        var key = patchValueResult.getEntryKey();
        cacheEntryPatchedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryPatchedEncoder
                .status(getOperationStatus(patchValueResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length());

        cacheEntryPatchedEncoder.requestId(patchValueResult.getRequestId());

        return cacheEntryPatchedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> int encodePatchValueResult(ReusableBytes cacheId, PatchValueResult<ReusableBytes, ReusableBytes, VT> patchValueResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        var key = patchValueResult.getEntryKey();
        cacheEntryPatchedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheEntryPatchedEncoder
                .status(getOperationStatus(patchValueResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length());

        cacheEntryPatchedEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheEntryPatchedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public <VT extends Reusable> void encodeAllCacheEntriesResult(ReusableBytes cacheId, GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, VT> getAllCacheEntriesResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        var values = getAllCacheEntriesResult.getValues();
        // Canonical (sorted-key) order so the streamed running hash is deterministic and matches the
        // cache's content hash and a near cache holding the same entries.
        var keys = sortedKeys(values, ReusableBytes.TEXT_ORDER);
        var status = getOperationStatus(getAllCacheEntriesResult.getStatus());
        var requestId = getAllCacheEntriesResult.getRequestId();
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
                                                          boolean endOfBatch, long hash, String requestId, ReusableBytes cacheId,
                                                          List<ReusableBytes> keys, Map<ReusableBytes, VT> values, int fromIndex, int count) {
        allCacheEntriesResultEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        allCacheEntriesResultEncoder
                .status(status)
                .endOfBatch(endOfBatch ? BooleanType.T : BooleanType.F)
                .hash(hash);

        var itemsEncoder = allCacheEntriesResultEncoder.itemsCount(count);
        for (int j = 0; j < count; j++) {
            var key = keys.get(fromIndex + j);
            var valueBytes = asBytes(values.get(key));
            itemsEncoder.next();
            itemsEncoder.putKey(key.buffer(), key.byteOffset(), key.length())
                    .putValue(valueBytes.buffer(), valueBytes.byteOffset(), valueBytes.length());
        }

        allCacheEntriesResultEncoder
                .requestId(requestId)
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());

        int length = allCacheEntriesResultEncoder.encodedLength() + headerEncoder.encodedLength();
        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    @Override
    public int encodeRemoveCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult, MutableDirectBuffer egressBuffer) {
        entryRemovedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryRemovedEncoder
                .status(getOperationStatus(removeCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .requestId(removeCacheEntryResult.getRequestId());

        return entryRemovedEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntryResult(ReusableBytes cacheId, ReusableBytes key, RemoveCacheEntryResult<ReusableBytes, ReusableBytes> removeCacheEntryResult, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        entryRemovedEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        entryRemovedEncoder
                .status(getOperationStatus(removeCacheEntryResult.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putKey(key.buffer(), key.byteOffset(), key.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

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
            var statsCacheId = v.getCacheId();
            itemsEncoder.next();
            itemsEncoder.added(v.addedCount);
            itemsEncoder.removed(v.removedCount);
            itemsEncoder.cleared(v.clearedCount);
            itemsEncoder.size(v.size);
            itemsEncoder.putCacheId(statsCacheId.buffer(), statsCacheId.byteOffset(), statsCacheId.length());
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
            var statsCacheId = v.getCacheId();
            itemsEncoder.next();
            itemsEncoder.added(v.addedCount);
            itemsEncoder.removed(v.removedCount);
            itemsEncoder.cleared(v.clearedCount);
            itemsEncoder.size(v.size);
            itemsEncoder.putCacheId(statsCacheId.buffer(), statsCacheId.byteOffset(), statsCacheId.length());
        });

        cacheStatsResultEncoder.putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheStatsResultEncoder.encodedLength() + headerEncoder.encodedLength();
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
            var timerCacheId = t.getCacheId();
            var timerKey = t.getKey();
            itemsEncoder.next();
            itemsEncoder.timerType(getTimerType(t.timerType));
            itemsEncoder.deadline(t.deadline);
            itemsEncoder.putCacheId(timerCacheId.buffer(), timerCacheId.byteOffset(), timerCacheId.length());
            itemsEncoder.putKey(timerKey.buffer(), timerKey.byteOffset(), timerKey.length());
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

    @Override
    public <VT extends Reusable> void encodeCacheSubscriptionResult(CacheSubscriptionResult<ReusableBytes, ReusableBytes, VT> subscriptionRequestResult,
                                                                   MutableDirectBuffer egressBuffer, Comparator<ReusableBytes> keyComparator, HydratingPublicationConsumer consumer) {
        var entries = subscriptionRequestResult.entries;
        var cacheId = subscriptionRequestResult.getCacheId();
        var requestId = subscriptionRequestResult.getRequestId();
        var status = getOperationStatus(subscriptionRequestResult.getStatus());
        boolean isResultEob = subscriptionRequestResult.isEob();

        if (entries == null || entries.isEmpty()) {
            encodeNonHydratingCacheSubscriptionResult(egressBuffer, consumer, status, isResultEob, cacheId, requestId);
            return;
        }

        var sortedKeys = sortedKeys(entries, keyComparator);
        int totalSize = sortedKeys.size();
        int batchSize = 100;

        for (int i = 0; i < totalSize; i += batchSize) {
            int currentBatchSize = Math.min(batchSize, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;

            cacheSubscriptionResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
            cacheSubscriptionResponseEncoder.status(status);

            cacheSubscriptionResponseEncoder.isEob((isLastBatch && isResultEob) ? BooleanType.T : BooleanType.F);

            var itemsEncoder = cacheSubscriptionResponseEncoder.itemsCount(currentBatchSize);

            for (int j = 0; j < currentBatchSize; j++) {
                var itemKey = sortedKeys.get(i + j);
                var itemValue = asBytes(entries.get(itemKey));
                itemsEncoder.next();
                itemsEncoder.putKey(itemKey.buffer(), itemKey.byteOffset(), itemKey.length())
                        .putValue(itemValue.buffer(), itemValue.byteOffset(), itemValue.length())
                        .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length());
            }

            cacheSubscriptionResponseEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                    .requestId(requestId);

            int lastEncodedLength = cacheSubscriptionResponseEncoder.encodedLength() + headerEncoder.encodedLength();

            consumer.setBuffer(egressBuffer);
            consumer.setLength(lastEncodedLength);
            consumer.accept(egressBuffer);
        }

    }

    private void encodeNonHydratingCacheSubscriptionResult(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, OperationStatus status, boolean isResultEob, ReusableBytes cacheId, String requestId) {
        cacheSubscriptionResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);

        cacheSubscriptionResponseEncoder.status(status)
                .isEob(isResultEob ? BooleanType.T : BooleanType.F)
                .itemsCount(0);

        cacheSubscriptionResponseEncoder.putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length()).requestId(requestId);

        int length = cacheSubscriptionResponseEncoder.encodedLength() + headerEncoder.encodedLength();

        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    @Override
    public int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<ReusableBytes> unsubscribeResponse, MutableDirectBuffer egressBuffer) {
        var cacheId = unsubscribeResponse.getCacheId();
        cacheUnsubscribeResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheUnsubscribeResponseEncoder
                .status(getOperationStatus(unsubscribeResponse.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .requestId(unsubscribeResponse.getRequestId());

        return cacheUnsubscribeResponseEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheUnsubscribeResponse(CacheUnsubscribeResult<ReusableBytes> unsubscribeResponse, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        var cacheId = unsubscribeResponse.getCacheId();
        cacheUnsubscribeResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        cacheUnsubscribeResponseEncoder
                .status(getOperationStatus(unsubscribeResponse.getStatus()))
                .putCacheId(cacheId.buffer(), cacheId.byteOffset(), cacheId.length())
                .putRequestId(requestIdView, 0, requestIdView.capacity());

        return cacheUnsubscribeResponseEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public void encodeBulkOpsResponse(BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableBytes> bulkCacheOpsResult, MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer) {
        var operations = bulkCacheOpsResult.getOperations();
        var requestId = bulkCacheOpsResult.getRequestId();
        boolean isResultEob = bulkCacheOpsResult.isEndOfBatch();
        int totalSize = operations.size();

        if (totalSize == 0) {
            encodeBulkOpsBatch(egressBuffer, consumer, isResultEob, requestId, operations, 0, 0);
            return;
        }

        for (int i = 0; i < totalSize; i += RESPONSE_BATCH_SIZE) {
            int currentBatchSize = Math.min(RESPONSE_BATCH_SIZE, totalSize - i);
            boolean isLastBatch = (i + currentBatchSize) == totalSize;
            encodeBulkOpsBatch(egressBuffer, consumer, isLastBatch && isResultEob, requestId, operations, i, currentBatchSize);
        }
    }

    private void encodeBulkOpsBatch(MutableDirectBuffer egressBuffer, HydratingPublicationConsumer consumer, boolean endOfBatch, String requestId,
                                    List<CacheOperationResultDetails<ReusableBytes, ReusableBytes, ReusableBytes>> operations, int fromIndex, int count) {
        bulkOperationResponseEncoder.wrapAndApplyHeader(egressBuffer, 0, headerEncoder);
        bulkOperationResponseEncoder.endOfBatch(endOfBatch ? BooleanType.T : BooleanType.F);

        var itemsEncoder = bulkOperationResponseEncoder.itemsCount(count);
        for (int j = 0; j < count; j++) {
            var op = operations.get(fromIndex + j);
            var opCacheId = op.getCacheId();
            var opKey = op.getKey();
            var opValue = op.getValue();
            itemsEncoder.next();
            itemsEncoder.operationStatus(OperationStatus.valueOf(op.getOperationStatus().toString()));
            putRequestId(itemsEncoder, op.requestId());
            itemsEncoder
                    .putCacheId(opCacheId.buffer(), opCacheId.byteOffset(), opCacheId.length())
                    .putKey(opKey.buffer(), opKey.byteOffset(), opKey.length())
                    .putValue(opValue.buffer(), opValue.byteOffset(), opValue.length());
        }

        bulkOperationResponseEncoder.requestId(requestId);

        int length = bulkOperationResponseEncoder.encodedLength() + headerEncoder.encodedLength();
        consumer.setBuffer(egressBuffer);
        consumer.setLength(length);
        consumer.accept(egressBuffer);
    }

    private static void putRequestId(BulkOperationResponseEncoder.ItemsEncoder itemsEncoder, RequestId requestId) {
        if (requestId.isByteBacked()) {
            itemsEncoder.putRequestId(requestId.buffer(), requestId.byteOffset(), requestId.length());
        } else {
            itemsEncoder.requestId(requestId.getRequestId());
        }
    }

    private OperationStatus getOperationStatus(CacheOperationStatus status) {
        switch(status){
            case CACHE_EXISTS -> {
                return OperationStatus.CACHE_EXISTS;
            }
            case DUPLICATE_SUBSCRIPTION -> {
                return OperationStatus.DUPLICATE_SUBSCRIPTION;
            }
            case UNKNOWN_CACHE -> {
                return OperationStatus.UNKNOWN_CACHE;
            }
            case UNKNOWN_KEY -> {
                return OperationStatus.UNKNOWN_KEY;
            }
            case UNKNOWN_SUBSCRIPTION -> {
                return OperationStatus.UNKNOWN_SUBSCRIPTION;
            }
            case SUCCESS -> {
                return OperationStatus.SUCCESS;
            }
            case NULL_VAL -> {
                return OperationStatus.NULL_VAL;
            }
            case NONE -> {
                return OperationStatus.NONE;
            }
            case ERROR -> {
                return OperationStatus.ERROR;
            }
        }

        return OperationStatus.NONE;
    }
}
