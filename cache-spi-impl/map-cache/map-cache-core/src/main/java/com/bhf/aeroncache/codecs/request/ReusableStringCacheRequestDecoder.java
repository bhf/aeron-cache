package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.*;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.DirectBuffer;

public class ReusableStringCacheRequestDecoder implements CacheRequestDecoder<ReusableString, ReusableString, ReusableString> {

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

    private final ReusableString reusableCacheId = new ReusableString();
    private final ReusableString reusableKey = new ReusableString();
    private final ReusableString reusableValue = new ReusableString();

    @Override
    public void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<ReusableString> createCacheRequestDetails) {
        createCacheRequestDetails.clear();
        createCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = createCacheDecoder.cacheId();
        createCacheRequestDetails.getCacheId().copyFrom(cacheId);

        var requestId = createCacheDecoder.requestId();
        createCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<ReusableString> createCacheRequestDetails, DirectBuffer requestIdView) {
        createCacheRequestDetails.clear();
        createCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = createCacheDecoder.cacheId();
        createCacheDecoder.wrapRequestId(requestIdView);
        createCacheRequestDetails.getCacheId().copyFrom(cacheId);
    }

    @Override
    public void decodeCacheSubscriptionRequest(DirectBuffer buffer, int offset, CacheSubscriptionRequestDetails<ReusableString, ReusableString> cacheSubscribeRequestDetails) {
        cacheSubscribeRequestDetails.clear();
        cacheSubscriptionRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var sendSnapshot = cacheSubscriptionRequestDecoder.sendSnapshot();
        boolean shouldSendInitialState = sendSnapshot==BooleanType.T;

        var itemsDecoder = cacheSubscriptionRequestDecoder.cacheIds();

        for(var op: itemsDecoder) {
            var mode = op.mode() == com.bhf.aeroncache.messages.SubscriptionMode.PATCH
                    ? com.bhf.aeroncache.models.requests.SubscriptionMode.PATCH
                    : com.bhf.aeroncache.models.requests.SubscriptionMode.FULL;
            cacheSubscribeRequestDetails.addSubscription(op.cacheId(), op.key(), mode);
        }

        var requestId = cacheSubscriptionRequestDecoder.requestId();
        cacheSubscribeRequestDetails.setSendSnapshot(shouldSendInitialState);
        cacheSubscribeRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<ReusableString> clearCacheRequestDetails) {
        clearCacheRequestDetails.clear();
        clearCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = clearCacheDecoder.cacheId();
        var requestId = clearCacheDecoder.requestId();
        clearCacheRequestDetails.getCacheId().copyFrom(cacheId);
        clearCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<ReusableString> clearCacheRequestDetails, DirectBuffer requestIdView) {
        clearCacheRequestDetails.clear();
        clearCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = clearCacheDecoder.cacheId();
        clearCacheDecoder.wrapRequestId(requestIdView);
        clearCacheRequestDetails.getCacheId().copyFrom(cacheId);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableString, ReusableString> removeCacheEntryRequestDetails) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = removeCacheEntryDecoder.cacheId();
        var key = removeCacheEntryDecoder.key();
        var requestId = removeCacheEntryDecoder.requestId();
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
        removeCacheEntryRequestDetails.getKey().copyFrom(key);
        removeCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableString, ReusableString> removeCacheEntryRequestDetails, DirectBuffer requestIdView) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = removeCacheEntryDecoder.cacheId();
        var key = removeCacheEntryDecoder.key();
        // Wrap the requestId var-data onto the view (zero-copy) instead of decoding it to a String.
        removeCacheEntryDecoder.wrapRequestId(requestIdView);
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
        removeCacheEntryRequestDetails.getKey().copyFrom(key);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableString, ReusableString> cancelItemRemovalRequestDetails) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = cancelItemRemovalDecoder.cacheId();
        var key = cancelItemRemovalDecoder.key();
        var requestId = cancelItemRemovalDecoder.requestId();
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheId);
        cancelItemRemovalRequestDetails.getKey().copyFrom(key);
        cancelItemRemovalRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableString, ReusableString> cancelItemRemovalRequestDetails, DirectBuffer requestIdView) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = cancelItemRemovalDecoder.cacheId();
        var key = cancelItemRemovalDecoder.key();
        // Wrap the requestId var-data onto the view (zero-copy) instead of decoding it to a String.
        cancelItemRemovalDecoder.wrapRequestId(requestIdView);
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheId);
        cancelItemRemovalRequestDetails.getKey().copyFrom(key);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> addCacheEntryRequestDetails) {
            addCacheEntryRequestDetails.clear();
            addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
            var ttl = addCacheEntryDecoder.ttl();
            var cacheId = addCacheEntryDecoder.cacheId();
            var requestID = addCacheEntryDecoder.requestId();
            var key = addCacheEntryDecoder.key();
            var value = addCacheEntryDecoder.entryValue();
            addCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
            addCacheEntryRequestDetails.getKey().copyFrom(key);
            addCacheEntryRequestDetails.getValue().copyFrom(value);
            addCacheEntryRequestDetails.setRequestId(requestID);
            addCacheEntryRequestDetails.setTtl(ttl);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableString, ReusableString, VT> addCacheEntryRequestDetails, DirectBuffer requestIdView) {
            addCacheEntryRequestDetails.clear();
            addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
            var ttl = addCacheEntryDecoder.ttl();
            var cacheId = addCacheEntryDecoder.cacheId();
            // Wrap the requestId var-data onto the view (zero-copy) instead of decoding it to a String.
            // This advances the decoder limit identically to requestId(), preserving the read order of
            // the following key/value var-data fields.
            addCacheEntryDecoder.wrapRequestId(requestIdView);
            var key = addCacheEntryDecoder.key();
            var value = addCacheEntryDecoder.entryValue();
            addCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
            addCacheEntryRequestDetails.getKey().copyFrom(key);
            addCacheEntryRequestDetails.getValue().copyFrom(value);
            addCacheEntryRequestDetails.setTtl(ttl);
    }

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableString, ReusableString, VT> patchValueRequestDetails) {
        patchValueRequestDetails.clear();
        patchCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = patchCacheEntryDecoder.cacheId();
        var requestId = patchCacheEntryDecoder.requestId();
        var key = patchCacheEntryDecoder.key();
        var value = patchCacheEntryDecoder.entryValue();
        patchValueRequestDetails.getCacheId().copyFrom(cacheId);
        patchValueRequestDetails.getKey().copyFrom(key);
        patchValueRequestDetails.getValue().copyFrom(value);
        patchValueRequestDetails.setRequestId(requestId);
    }

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableString, ReusableString, VT> patchValueRequestDetails, DirectBuffer requestIdView) {
        patchValueRequestDetails.clear();
        patchCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = patchCacheEntryDecoder.cacheId();
        // Wrap the requestId var-data onto the view (zero-copy) instead of decoding it to a String.
        // This advances the decoder limit identically to requestId(), preserving read order of the
        // following key/value var-data fields.
        patchCacheEntryDecoder.wrapRequestId(requestIdView);
        var key = patchCacheEntryDecoder.key();
        var value = patchCacheEntryDecoder.entryValue();
        patchValueRequestDetails.getCacheId().copyFrom(cacheId);
        patchValueRequestDetails.getKey().copyFrom(key);
        patchValueRequestDetails.getValue().copyFrom(value);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getCacheEntryDecoder.cacheId();
        var key = getCacheEntryDecoder.key();
        var requestId = getCacheEntryDecoder.requestId();
        getCacheEntryRequestDetails.getKey().copyFrom(key);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
        getCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableString, ReusableString> getCacheEntryRequestDetails, DirectBuffer requestIdView) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getCacheEntryDecoder.cacheId();
        var key = getCacheEntryDecoder.key();
        // Wrap the requestId var-data onto the view (zero-copy) instead of decoding it to a String;
        // it is the last var-data field, so this simply advances the decoder limit to the message end.
        getCacheEntryDecoder.wrapRequestId(requestIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(key);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheId);
    }

    @Override
    public void decodeGetAllCacheEntriesRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableString> getAllCacheEntriesRequestDetails) {
        getAllCacheEntriesRequestDetails.clear();
        getAllCacheEntriesDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getAllCacheEntriesDecoder.cacheId();
        var requestId = getAllCacheEntriesDecoder.requestId();
        getAllCacheEntriesRequestDetails.getCacheId().copyFrom(cacheId);
        getAllCacheEntriesRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableString> getCacheHashRequestDetails) {
        getCacheHashRequestDetails.clear();
        getCacheHashDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getCacheHashDecoder.cacheId();
        var requestId = getCacheHashDecoder.requestId();
        getCacheHashRequestDetails.getCacheId().copyFrom(cacheId);
        getCacheHashRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableString> getCacheHashRequestDetails, DirectBuffer requestIdView) {
        getCacheHashRequestDetails.clear();
        getCacheHashDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getCacheHashDecoder.cacheId();
        getCacheHashDecoder.wrapRequestId(requestIdView);
        getCacheHashRequestDetails.getCacheId().copyFrom(cacheId);
    }

    @Override
    public void decodeGetDeleteCacheRequest(DirectBuffer buffer, int offset, DeleteCacheRequestDetails<ReusableString> deleteCacheRequestDetails) {
        deleteCacheRequestDetails.clear();
        deleteCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = deleteCacheDecoder.cacheId();
        var requestId = deleteCacheDecoder.requestId();
        deleteCacheRequestDetails.getCacheId().copyFrom(cacheId);
        deleteCacheRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetDeleteCacheRequest(DirectBuffer buffer, int offset, DeleteCacheRequestDetails<ReusableString> deleteCacheRequestDetails, DirectBuffer requestIdView) {
        deleteCacheRequestDetails.clear();
        deleteCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = deleteCacheDecoder.cacheId();
        deleteCacheDecoder.wrapRequestId(requestIdView);
        deleteCacheRequestDetails.getCacheId().copyFrom(cacheId);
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
        var requestId = getAllTimersDecoder.requestId();
        getAllTimersRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheUnsubscribeRequest(DirectBuffer buffer, int offset, CacheUnsubscribeRequestDetails<ReusableString> cacheUnsubscribeRequestDetails) {
        cacheUnsubscribeRequestDetails.clear();
        cacheUnsubscribeRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = cacheUnsubscribeRequestDecoder.cacheId();
        var requestId = cacheUnsubscribeRequestDecoder.requestId();
        cacheUnsubscribeRequestDetails.getCacheId().clear();
        cacheUnsubscribeRequestDetails.getCacheId().copyFrom(cacheId);
        cacheUnsubscribeRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheUnsubscribeRequest(DirectBuffer buffer, int offset, CacheUnsubscribeRequestDetails<ReusableString> cacheUnsubscribeRequestDetails, DirectBuffer requestIdView) {
        cacheUnsubscribeRequestDetails.clear();
        cacheUnsubscribeRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = cacheUnsubscribeRequestDecoder.cacheId();
        cacheUnsubscribeRequestDecoder.wrapRequestId(requestIdView);
        cacheUnsubscribeRequestDetails.getCacheId().clear();
        cacheUnsubscribeRequestDetails.getCacheId().copyFrom(cacheId);
    }

    @Override
    public void decodeBulkCacheOperationsRequest(DirectBuffer buffer, int offset, BulkCacheOpsRequestDetails<ReusableString, ReusableString, ReusableString> bulkCacheOpsRequestDetails) {
        bulkCacheOpsRequestDetails.clear();
        bulkOperationRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);

        var itemsDecoder = bulkOperationRequestDecoder.items();
        decodeCacheOperations(bulkCacheOpsRequestDetails, itemsDecoder);

        var requestId = bulkOperationRequestDecoder.requestId();
        bulkCacheOpsRequestDetails.setRequestId(requestId);
    }

    private void decodeCacheOperations(BulkCacheOpsRequestDetails<ReusableString, ReusableString, ReusableString> bulkCacheOpsRequestDetails, BulkOperationRequestDecoder.ItemsDecoder itemsDecoder) {
        for(var op: itemsDecoder) {
            var opType = op.operationType();
            var ttl = op.ttl();
            var counterValue = op.counterValue();
            var requestId = op.requestId();
            var cacheId = op.cacheId();
            var key = op.key();
            var value = op.value();

            reusableCacheId.clear();
            reusableKey.clear();
            reusableValue.clear();

            reusableCacheId.copyFrom(cacheId);
            reusableKey.copyFrom(key);
            reusableValue.copyFrom(value);

            bulkCacheOpsRequestDetails.addOperation(
                    com.bhf.aeroncache.models.bulk.requests.BulkOperationType.valueOf(opType.toString()),
                    ttl, counterValue, requestId, reusableCacheId, reusableKey, reusableValue);
        }
    }

}
