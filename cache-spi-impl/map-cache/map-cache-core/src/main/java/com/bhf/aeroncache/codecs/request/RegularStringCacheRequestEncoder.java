package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BytesCacheOperation;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.List;

/**
 * Encode requests going to Aeron Cache.
 */
public class RegularStringCacheRequestEncoder implements CacheRequestEncoder<String, String, String> {

    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final CreateCacheEncoder createCacheEncoder = new CreateCacheEncoder();
    private final AddCacheEntryEncoder addCacheEntryEncoder = new AddCacheEntryEncoder();
    private final GetCacheEntryEncoder getCacheEntryEncoder = new GetCacheEntryEncoder();
    private final ClearCacheEncoder clearCacheEncoder = new ClearCacheEncoder();
    private final DeleteCacheEncoder deleteCacheEncoder = new DeleteCacheEncoder();
    private final RemoveCacheEntryEncoder removeCacheEntryEncoder = new RemoveCacheEntryEncoder();
    private final CancelCacheItemRemovalEncoder cancelCacheItemRemovalEncoder = new CancelCacheItemRemovalEncoder();
    private final PatchCacheEntryEncoder patchCacheEntryEncoder = new PatchCacheEntryEncoder();
    private final GetAllCacheEntriesEncoder getAllCacheEntriesEncoder = new GetAllCacheEntriesEncoder();
    private final GetCacheHashEncoder getCacheHashEncoder = new GetCacheHashEncoder();
    private final CacheSubscriptionRequestEncoder cacheSubscriptionRequestEncoder = new CacheSubscriptionRequestEncoder();
    private final CacheUnsubscribeRequestEncoder cacheUnsubscribeRequestEncoder = new CacheUnsubscribeRequestEncoder();
    private final GetCacheStatsEncoder getCacheStatsEncoder = new GetCacheStatsEncoder();
    private final GetAllTimersEncoder getAllTimersEncoder = new GetAllTimersEncoder();
    private final BulkOperationRequestEncoder bulkOpsEncoder = new BulkOperationRequestEncoder();

    @Override
    public int encodeCreateCacheRequest(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {
        createCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId)
                .requestId(requestId);
        return createCacheEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntry(String requestId, String cacheId, String key, String value, long ttl, MutableDirectBuffer msgBuffer) {
        addCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .ttl(ttl)
                .cacheId(cacheId)
                .requestId(requestId)
                .key(key)
                .entryValue(value);
        return addCacheEntryEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheEntry(String requestId, String cacheId, String key, MutableDirectBuffer msgBuffer) {
        getCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).key(key).requestId(requestId);
        return getCacheEntryEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeClearCache(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {
        clearCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).requestId(requestId);
        return clearCacheEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {
        deleteCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).requestId(requestId);
        return deleteCacheEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntry(String requestId, String cacheId, String key, MutableDirectBuffer msgBuffer) {
        removeCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).key(key).requestId(requestId);
        return removeCacheEntryEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeCancelItemRemoval(String requestId, String cacheId, String key, MutableDirectBuffer msgBuffer) {
        cancelCacheItemRemovalEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).key(key).requestId(requestId);
        return cancelCacheItemRemovalEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodePatchValue(String requestId, String cacheId, String key, String value, MutableDirectBuffer msgBuffer) {
        patchCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId)
                .requestId(requestId)
                .key(key)
                .entryValue(value);
        return patchCacheEntryEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheEntries(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {        getAllCacheEntriesEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).requestId(requestId);
        return getAllCacheEntriesEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheHash(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {
        getCacheHashEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).requestId(requestId);
        return getCacheHashEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    // Zero-copy overloads: each mirrors the var-data call order of its String counterpart (the order that round-trips
    // with the decoder); view arguments are length-bounded (capacity == field length).

    @Override
    public int encodeCreateCacheRequest(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        createCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .requestId(requestId);
        return createCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, MutableDirectBuffer msgBuffer) {
        addCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .ttl(ttl)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .requestId(requestId)
                .putKey(key, 0, key.capacity())
                .putEntryValue(value, 0, value.capacity());
        return addCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodePatchValue(String requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, MutableDirectBuffer msgBuffer) {
        patchCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .requestId(requestId)
                .putKey(key, 0, key.capacity())
                .putEntryValue(value, 0, value.capacity());
        return patchCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntry(String requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        removeCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putKey(key, 0, key.capacity())
                .requestId(requestId);
        return removeCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCancelItemRemoval(String requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        cancelCacheItemRemovalEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putKey(key, 0, key.capacity())
                .requestId(requestId);
        return cancelCacheItemRemovalEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeClearCache(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        clearCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .requestId(requestId);
        return clearCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(String requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        deleteCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .requestId(requestId);
        return deleteCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    // Full zero-copy overloads: the requestId travels as a DirectBuffer view too, in the same var-data call order.

    @Override
    public int encodeCreateCacheRequest(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        createCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return createCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeClearCache(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        clearCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return clearCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeDeleteCache(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        deleteCacheEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return deleteCacheEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCancelItemRemoval(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        cancelCacheItemRemovalEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putKey(key, 0, key.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return cancelCacheItemRemovalEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetAllCacheStats(DirectBuffer requestId, MutableDirectBuffer msgBuffer) {
        getCacheStatsEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putRequestId(requestId, 0, requestId.capacity());
        return getCacheStatsEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetAllTimers(DirectBuffer requestId, MutableDirectBuffer msgBuffer) {
        getAllTimersEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putRequestId(requestId, 0, requestId.capacity());
        return getAllTimersEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeAddCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, long ttl, MutableDirectBuffer msgBuffer) {
        addCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .ttl(ttl)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity())
                .putKey(key, 0, key.capacity())
                .putEntryValue(value, 0, value.capacity());
        return addCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodePatchValue(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, DirectBuffer value, MutableDirectBuffer msgBuffer) {
        patchCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity())
                .putKey(key, 0, key.capacity())
                .putEntryValue(value, 0, value.capacity());
        return patchCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeRemoveCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        removeCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putKey(key, 0, key.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return removeCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer key, MutableDirectBuffer msgBuffer) {
        getCacheEntryEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putKey(key, 0, key.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return getCacheEntryEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheEntries(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        getAllCacheEntriesEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return getAllCacheEntriesEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetCacheHash(DirectBuffer requestId, DirectBuffer cacheId, MutableDirectBuffer msgBuffer) {
        getCacheHashEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .putCacheId(cacheId, 0, cacheId.capacity())
                .putRequestId(requestId, 0, requestId.capacity());
        return getCacheHashEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheSubscribe(String requestId, List<String> cacheId, List<String> keys, List<com.bhf.aeroncache.models.requests.SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer msgBuffer) {
        cacheSubscriptionRequestEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .sendSnapshot(sendSnapshot ? BooleanType.T : BooleanType.F);

        var itemsEncoder = cacheSubscriptionRequestEncoder.cacheIdsCount(cacheId.size());

        for (int i = 0; i < cacheId.size(); i++) {
            itemsEncoder.next();
            itemsEncoder.mode(modes.get(i) == com.bhf.aeroncache.models.requests.SubscriptionMode.PATCH ? SubscriptionMode.PATCH : SubscriptionMode.FULL);
            itemsEncoder.cacheId(cacheId.get(i));
            String key = keys.get(i);
            itemsEncoder.key(key == null ? "" : key);
        }

        cacheSubscriptionRequestEncoder.requestId(requestId);
        return cacheSubscriptionRequestEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeCacheUnsubscribe(String requestId, String cacheId, MutableDirectBuffer msgBuffer) {
        cacheUnsubscribeRequestEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .cacheId(cacheId).requestId(requestId);
        return cacheUnsubscribeRequestEncoder.encodedLength()+headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetAllCacheStats(String requestId, MutableDirectBuffer msgBuffer) {
        getCacheStatsEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .requestId(requestId);
        return getCacheStatsEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeGetAllTimers(String requestId, MutableDirectBuffer msgBuffer) {
        getAllTimersEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder)
                .requestId(requestId);
        return getAllTimersEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    @Override
    public int encodeBulkOperations(String requestId, BulkOpsRequest request, MutableDirectBuffer msgBuffer) {
        encodeBulkItems(request, msgBuffer);
        bulkOpsEncoder.requestId(requestId);
        return bulkOpsEncoder.encodedLength()+ headerEncoder.encodedLength();
    }

    @Override
    public int encodeBulkOperations(DirectBuffer requestId, BulkOpsRequest request, MutableDirectBuffer msgBuffer) {
        encodeBulkItems(request, msgBuffer);
        bulkOpsEncoder.putRequestId(requestId, 0, requestId.capacity());
        return bulkOpsEncoder.encodedLength() + headerEncoder.encodedLength();
    }

    /** Encode everything but the trailing request id; operations held as bytes are written without becoming Strings. */
    private void encodeBulkItems(BulkOpsRequest request, MutableDirectBuffer msgBuffer) {
        bulkOpsEncoder.wrapAndApplyHeader(msgBuffer, 0, headerEncoder);
        var operations = request.operations();
        var itemsEncoder = bulkOpsEncoder.itemsCount(operations.size());

        for (int i = 0; i < operations.size(); i++) {
            itemsEncoder.next();
            var op = operations.get(i);
            itemsEncoder.operationType(BulkOperationType.valueOf(op.operationType().name()))
                    .ttl(op.ttl())
                    .counterValue(op.counterValue());
            if (op instanceof BytesCacheOperation bytes) {
                itemsEncoder
                        .putRequestId(bytes.requestIdBytes(), 0, bytes.requestIdBytes().capacity())
                        .putCacheId(bytes.cacheIdBytes(), 0, bytes.cacheIdBytes().capacity())
                        .putKey(bytes.keyBytes(), 0, bytes.keyBytes().capacity())
                        .putValue(bytes.valueBytes(), 0, bytes.valueBytes().capacity());
            } else {
                itemsEncoder
                        .requestId(op.requestId())
                        .cacheId(op.cacheId())
                        .key(op.key())
                        .value(op.value());
            }
        }
    }
}
