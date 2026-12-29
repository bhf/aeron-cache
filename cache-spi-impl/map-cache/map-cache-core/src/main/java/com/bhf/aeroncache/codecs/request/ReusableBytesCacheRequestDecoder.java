package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * Buffer-backed counterpart to {@link ReusableStringCacheRequestDecoder}.
 *
 * <p>The wire format is unchanged (SBE {@code varStringEncoding} = length-prefixed UTF-8). The
 * difference is purely internal: the var-data fields are wrapped zero-copy
 * ({@code wrapCacheId}/{@code wrapKey}/{@code wrapEntryValue}) and their bytes copied straight into
 * the request details' owning {@link ReusableBytes}, rather than first materialising a {@code String}.
 * The requestId still goes through the String bridge on the non-flyweight add decode; the flyweight
 * {@code decodeAddCacheEntryRequest} overload wraps it zero-copy for echo instead.</p>
 */
public class ReusableBytesCacheRequestDecoder implements CacheRequestDecoder<ReusableBytes, ReusableBytes, ReusableBytes> {

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final CreateCacheDecoder createCacheDecoder = new CreateCacheDecoder();
    private final CacheSubscriptionRequestDecoder cacheSubscriptionRequestDecoder = new CacheSubscriptionRequestDecoder();
    private final ClearCacheDecoder clearCacheDecoder = new ClearCacheDecoder();
    private final RemoveCacheEntryDecoder removeCacheEntryDecoder = new RemoveCacheEntryDecoder();
    private final CancelCacheItemRemovalDecoder cancelItemRemovalDecoder = new CancelCacheItemRemovalDecoder();
    private final AddCacheEntryDecoder addCacheEntryDecoder = new AddCacheEntryDecoder();
    private final PatchCacheEntryDecoder patchCacheEntryDecoder = new PatchCacheEntryDecoder();
    private final GetCacheEntryDecoder getCacheEntryDecoder = new GetCacheEntryDecoder();
    private final GetAllCacheEntriesDecoder getAllCacheEntriesDecoder = new GetAllCacheEntriesDecoder();
    private final GetCacheHashDecoder getCacheHashDecoder = new GetCacheHashDecoder();
    private final DeleteCacheDecoder deleteCacheDecoder = new DeleteCacheDecoder();
    private final GetCacheStatsDecoder getCacheStatsDecoder = new GetCacheStatsDecoder();
    private final GetAllTimersDecoder getAllTimersDecoder = new GetAllTimersDecoder();
    private final CacheUnsubscribeRequestDecoder cacheUnsubscribeRequestDecoder = new CacheUnsubscribeRequestDecoder();
    private final BulkOperationRequestDecoder bulkOperationRequestDecoder = new BulkOperationRequestDecoder();

    private final ReusableBytes reusableCacheId = new ReusableBytes();
    private final ReusableBytes reusableKey = new ReusableBytes();
    private final ReusableBytes reusableValue = new ReusableBytes();

    // Zero-copy views onto the inbound buffer's var-data; content is copied out before the next wrap.
    private final UnsafeBuffer cacheIdView = new UnsafeBuffer();
    private final UnsafeBuffer requestIdView = new UnsafeBuffer();
    private final UnsafeBuffer keyView = new UnsafeBuffer();
    private final UnsafeBuffer valueView = new UnsafeBuffer();

    @Override
    public void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<ReusableBytes> createCacheRequestDetails) {
        createCacheRequestDetails.clear();
        createCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        createCacheDecoder.wrapCacheId(cacheIdView);
        createCacheRequestDetails.getCacheId().copyFrom(cacheIdView);

        var requestId = createCacheDecoder.requestId();
        createCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<ReusableBytes> createCacheRequestDetails, DirectBuffer requestIdView) {
        createCacheRequestDetails.clear();
        createCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        createCacheDecoder.wrapCacheId(cacheIdView);
        createCacheDecoder.wrapRequestId(requestIdView);
        createCacheRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeCacheSubscriptionRequest(DirectBuffer buffer, int offset, CacheSubscriptionRequestDetails<ReusableBytes, ReusableBytes> cacheSubscribeRequestDetails) {
        cacheSubscribeRequestDetails.clear();
        cacheSubscriptionRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var sendSnapshot = cacheSubscriptionRequestDecoder.sendSnapshot();
        boolean shouldSendInitialState = sendSnapshot==BooleanType.T;

        var itemsDecoder = cacheSubscriptionRequestDecoder.cacheIds();

        for(var op: itemsDecoder) {
            var mode = op.mode() == com.bhf.aeroncache.messages.SubscriptionMode.PATCH
                    ? com.bhf.aeroncache.models.requests.SubscriptionMode.PATCH
                    : com.bhf.aeroncache.models.requests.SubscriptionMode.FULL;
            // Views over the message, copied by addSubscription. Wrapped in the order the fields are encoded.
            op.wrapCacheId(cacheIdView);
            op.wrapKey(keyView);
            reusableCacheId.wrap(cacheIdView);
            reusableKey.wrap(keyView);
            cacheSubscribeRequestDetails.addSubscription(reusableCacheId, reusableKey.isEmpty() ? null : reusableKey, mode);
        }

        cacheSubscriptionRequestDecoder.wrapRequestId(requestIdView);
        cacheSubscribeRequestDetails.setSendSnapshot(shouldSendInitialState);
        cacheSubscribeRequestDetails.requestId().wrapRequestId(requestIdView);
    }

    @Override
    public void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<ReusableBytes> clearCacheRequestDetails) {
        clearCacheRequestDetails.clear();
        clearCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        clearCacheDecoder.wrapCacheId(cacheIdView);
        var requestId = clearCacheDecoder.requestId();
        clearCacheRequestDetails.getCacheId().copyFrom(cacheIdView);
        clearCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<ReusableBytes> clearCacheRequestDetails, DirectBuffer requestIdView) {
        clearCacheRequestDetails.clear();
        clearCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        clearCacheDecoder.wrapCacheId(cacheIdView);
        clearCacheDecoder.wrapRequestId(requestIdView);
        clearCacheRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableBytes, ReusableBytes> removeCacheEntryRequestDetails) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy; avoids a String. Wrapped at the same point cacheId() was read.
        removeCacheEntryDecoder.wrapCacheId(cacheIdView);
        removeCacheEntryDecoder.wrapKey(keyView);
        var requestId = removeCacheEntryDecoder.requestId();
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(keyView);
        removeCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableBytes, ReusableBytes> removeCacheEntryRequestDetails, DirectBuffer requestIdView) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap cacheId and requestId onto views (zero-copy); each wrap/read advances the decoder limit
        // identically to its accessor, preserving read order (cacheId, key, requestId).
        removeCacheEntryDecoder.wrapCacheId(cacheIdView);
        removeCacheEntryDecoder.wrapKey(keyView);
        removeCacheEntryDecoder.wrapRequestId(requestIdView);
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(keyView);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy; avoids a String. Wrapped at the same point cacheId() was read.
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        cancelItemRemovalDecoder.wrapKey(keyView);
        var requestId = cancelItemRemovalDecoder.requestId();
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(keyView);
        cancelItemRemovalRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails, DirectBuffer requestIdView) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap cacheId and requestId onto views (zero-copy); each wrap/read advances the decoder limit
        // identically to its accessor, preserving read order (cacheId, key, requestId).
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        cancelItemRemovalDecoder.wrapKey(keyView);
        cancelItemRemovalDecoder.wrapRequestId(requestIdView);
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(keyView);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableBytes, ReusableBytes, VT> addCacheEntryRequestDetails) {
            addCacheEntryRequestDetails.clear();
            addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
            var ttl = addCacheEntryDecoder.ttl();
            // Wrap the var-data fields zero-copy and copy bytes straight into the owning reusables,
            // avoiding a String (and its UTF-8 re-encode) for the cacheId and the hot key/value fields.
            addCacheEntryDecoder.wrapCacheId(cacheIdView);
            var requestID = addCacheEntryDecoder.requestId();
            addCacheEntryDecoder.wrapKey(keyView);
            addCacheEntryDecoder.wrapEntryValue(valueView);
            addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
            addCacheEntryRequestDetails.getKey().copyFrom(keyView);
            addCacheEntryRequestDetails.getValue().copyFrom(valueView);
            addCacheEntryRequestDetails.setRequestId(requestID);
            addCacheEntryRequestDetails.setTtl(ttl);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableBytes, ReusableBytes, VT> addCacheEntryRequestDetails, DirectBuffer requestIdView) {
            addCacheEntryRequestDetails.clear();
            addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
            var ttl = addCacheEntryDecoder.ttl();
            // Wrap every var-data field onto a view (zero-copy) instead of decoding it to a String.
            // Each wrap advances the decoder limit identically to its accessor, preserving read order.
            addCacheEntryDecoder.wrapCacheId(cacheIdView);
            addCacheEntryDecoder.wrapRequestId(requestIdView);
            addCacheEntryDecoder.wrapKey(keyView);
            addCacheEntryDecoder.wrapEntryValue(valueView);
            addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
            addCacheEntryRequestDetails.getKey().copyFrom(keyView);
            addCacheEntryRequestDetails.getValue().copyFrom(valueView);
            addCacheEntryRequestDetails.setTtl(ttl);
    }

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableBytes, ReusableBytes, VT> patchValueRequestDetails) {
        patchValueRequestDetails.clear();
        patchCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String (and its UTF-8 re-encode). Wrapped at the same point cacheId() was read.
        patchCacheEntryDecoder.wrapCacheId(cacheIdView);
        var requestId = patchCacheEntryDecoder.requestId();
        patchCacheEntryDecoder.wrapKey(keyView);
        patchCacheEntryDecoder.wrapEntryValue(valueView);
        patchValueRequestDetails.getCacheId().copyFrom(cacheIdView);
        patchValueRequestDetails.getKey().copyFrom(keyView);
        patchValueRequestDetails.getValue().copyFrom(valueView);
        patchValueRequestDetails.setRequestId(requestId);
    }

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableBytes, ReusableBytes, VT> patchValueRequestDetails, DirectBuffer requestIdView) {
        patchValueRequestDetails.clear();
        patchCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap every var-data field onto a view (zero-copy) instead of decoding it to a String.
        // Each wrap advances the decoder limit identically to its accessor, preserving read order.
        patchCacheEntryDecoder.wrapCacheId(cacheIdView);
        patchCacheEntryDecoder.wrapRequestId(requestIdView);
        patchCacheEntryDecoder.wrapKey(keyView);
        patchCacheEntryDecoder.wrapEntryValue(valueView);
        patchValueRequestDetails.getCacheId().copyFrom(cacheIdView);
        patchValueRequestDetails.getKey().copyFrom(keyView);
        patchValueRequestDetails.getValue().copyFrom(valueView);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableBytes, ReusableBytes> getCacheEntryRequestDetails) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId and key var-data zero-copy and copy their bytes straight into the owning
        // reusables, avoiding a String (and its UTF-8 re-encode). Wrapped in wire order (cacheId, key).
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        var requestId = getCacheEntryDecoder.requestId();
        getCacheEntryRequestDetails.getKey().copyFrom(keyView);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableBytes, ReusableBytes> getCacheEntryRequestDetails, DirectBuffer requestIdView) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap every var-data field onto a view (zero-copy) instead of decoding it to a String.
        // Each wrap advances the decoder limit identically to its accessor, preserving read order.
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        getCacheEntryDecoder.wrapRequestId(requestIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(keyView);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeGetAllCacheEntriesRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableBytes> getAllCacheEntriesRequestDetails) {
        getAllCacheEntriesRequestDetails.clear();
        getAllCacheEntriesDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getAllCacheEntriesDecoder.wrapCacheId(cacheIdView);
        getAllCacheEntriesDecoder.wrapRequestId(requestIdView);
        getAllCacheEntriesRequestDetails.getCacheId().copyFrom(cacheIdView);
        getAllCacheEntriesRequestDetails.requestId().wrapRequestId(requestIdView);
    }

    @Override
    public void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableBytes> getCacheHashRequestDetails) {
        getCacheHashRequestDetails.clear();
        getCacheHashDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getCacheHashDecoder.wrapCacheId(cacheIdView);
        var requestId = getCacheHashDecoder.requestId();
        getCacheHashRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheHashRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableBytes> getCacheHashRequestDetails, DirectBuffer requestIdView) {
        getCacheHashRequestDetails.clear();
        getCacheHashDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getCacheHashDecoder.wrapCacheId(cacheIdView);
        getCacheHashDecoder.wrapRequestId(requestIdView);
        getCacheHashRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeGetDeleteCacheRequest(DirectBuffer buffer, int offset, DeleteCacheRequestDetails<ReusableBytes> deleteCacheRequestDetails) {
        deleteCacheRequestDetails.clear();
        deleteCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        deleteCacheDecoder.wrapCacheId(cacheIdView);
        var requestId = deleteCacheDecoder.requestId();
        deleteCacheRequestDetails.getCacheId().copyFrom(cacheIdView);
        deleteCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetDeleteCacheRequest(DirectBuffer buffer, int offset, DeleteCacheRequestDetails<ReusableBytes> deleteCacheRequestDetails, DirectBuffer requestIdView) {
        deleteCacheRequestDetails.clear();
        deleteCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        deleteCacheDecoder.wrapCacheId(cacheIdView);
        deleteCacheDecoder.wrapRequestId(requestIdView);
        deleteCacheRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeGetCacheStatsRequest(DirectBuffer buffer, int offset, GetCacheStatsRequestDetails getCacheStatsRequestDetails) {
        getCacheStatsRequestDetails.clear();
        getCacheStatsDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var requestId = getCacheStatsDecoder.requestId();
        getCacheStatsRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheStatsRequest(DirectBuffer buffer, int offset, GetCacheStatsRequestDetails getCacheStatsRequestDetails, DirectBuffer requestIdView) {
        getCacheStatsRequestDetails.clear();
        getCacheStatsDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getCacheStatsDecoder.wrapRequestId(requestIdView);
    }

    @Override
    public void decodeGetAllTimersRequest(DirectBuffer buffer, int offset, GetAllTimersRequestDetails getAllTimersRequestDetails) {
        getAllTimersRequestDetails.clear();
        getAllTimersDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getAllTimersDecoder.wrapRequestId(requestIdView);
        getAllTimersRequestDetails.requestId().wrapRequestId(requestIdView);
    }

    @Override
    public void decodeGetCacheUnsubscribeRequest(DirectBuffer buffer, int offset, CacheUnsubscribeRequestDetails<ReusableBytes> cacheUnsubscribeRequestDetails) {
        cacheUnsubscribeRequestDetails.clear();
        cacheUnsubscribeRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        cacheUnsubscribeRequestDecoder.wrapCacheId(cacheIdView);
        var requestId = cacheUnsubscribeRequestDecoder.requestId();
        cacheUnsubscribeRequestDetails.getCacheId().clear();
        cacheUnsubscribeRequestDetails.getCacheId().copyFrom(cacheIdView);
        cacheUnsubscribeRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheUnsubscribeRequest(DirectBuffer buffer, int offset, CacheUnsubscribeRequestDetails<ReusableBytes> cacheUnsubscribeRequestDetails, DirectBuffer requestIdView) {
        cacheUnsubscribeRequestDetails.clear();
        cacheUnsubscribeRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        cacheUnsubscribeRequestDecoder.wrapCacheId(cacheIdView);
        cacheUnsubscribeRequestDecoder.wrapRequestId(requestIdView);
        cacheUnsubscribeRequestDetails.getCacheId().clear();
        cacheUnsubscribeRequestDetails.getCacheId().copyFrom(cacheIdView);
    }

    @Override
    public void decodeBulkCacheOperationsRequest(DirectBuffer buffer, int offset, BulkCacheOpsRequestDetails<ReusableBytes, ReusableBytes, ReusableBytes> bulkCacheOpsRequestDetails) {
        bulkCacheOpsRequestDetails.clear();
        bulkOperationRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var itemsDecoder = bulkOperationRequestDecoder.items();
        decodeCacheOperations(bulkCacheOpsRequestDetails, itemsDecoder);

        bulkOperationRequestDecoder.wrapRequestId(requestIdView);
        bulkCacheOpsRequestDetails.requestId().wrapRequestId(requestIdView);
    }

    private void decodeCacheOperations(BulkCacheOpsRequestDetails<ReusableBytes, ReusableBytes, ReusableBytes> bulkCacheOpsRequestDetails, BulkOperationRequestDecoder.ItemsDecoder itemsDecoder) {
        for(var op: itemsDecoder) {
            var opType = op.operationType();
            var ttl = op.ttl();
            var counterValue = op.counterValue();
            // Views over the message, copied by addOperation. Wrapped in the order the fields are encoded.
            op.wrapRequestId(requestIdView);
            op.wrapCacheId(cacheIdView);
            op.wrapKey(keyView);
            op.wrapValue(valueView);
            reusableCacheId.wrap(cacheIdView);
            reusableKey.wrap(keyView);
            reusableValue.wrap(valueView);

            bulkCacheOpsRequestDetails.addOperation(
                    com.bhf.aeroncache.models.bulk.requests.BulkOperationType.valueOf(opType.toString()),
                    ttl, counterValue, requestIdView, reusableCacheId, reusableKey, reusableValue);
        }
    }

}
