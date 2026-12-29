package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.messages.*;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.requests.*;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

public class ReusableBytesCountersCacheRequestDecoder implements CountersCacheRequestDecoder<ReusableBytes, ReusableBytes, ReusableLong> {

    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final CreateCounterCacheDecoder createCacheDecoder = new CreateCounterCacheDecoder();
    private final CounterCacheSubscriptionRequestDecoder cacheSubscriptionRequestDecoder = new CounterCacheSubscriptionRequestDecoder();
    private final ClearCounterCacheRequestDecoder clearCacheDecoder = new ClearCounterCacheRequestDecoder();
    private final RemoveCounterRequestDecoder removeCacheEntryDecoder = new RemoveCounterRequestDecoder();
    private final CancelCounterItemRemovalDecoder cancelItemRemovalDecoder = new CancelCounterItemRemovalDecoder();
    private final AddCounterRequestDecoder addCacheEntryDecoder = new AddCounterRequestDecoder();
    private final GetCounterCacheEntryDecoder getCacheEntryDecoder = new GetCounterCacheEntryDecoder();
    private final GetAllCounterCacheEntriesDecoder getAllCacheEntriesDecoder = new GetAllCounterCacheEntriesDecoder();
    private final DeleteCounterCacheDecoder deleteCacheDecoder = new DeleteCounterCacheDecoder();
    private final GetCounterStatsDecoder getCacheStatsDecoder = new GetCounterStatsDecoder();
    private final CounterCacheUnsubscribeRequestDecoder cacheUnsubscribeRequestDecoder = new CounterCacheUnsubscribeRequestDecoder();
    private final BulkOperationRequestDecoder bulkOperationRequestDecoder = new BulkOperationRequestDecoder();
    private final IncrementCounterRequestDecoder incrementCounterRequestDecoder = new IncrementCounterRequestDecoder();
    private final DecrementCounterRequestDecoder decrementCounterRequestDecoder = new DecrementCounterRequestDecoder();
    private final SetCounterRequestDecoder setCounterRequestDecoder = new SetCounterRequestDecoder();
    private final GetCounterCacheHashDecoder getCacheHashDecoder = new GetCounterCacheHashDecoder();

    // Zero-copy view onto the inbound buffer's cacheId var-data; content is copied out before the next wrap.
    private final UnsafeBuffer cacheIdView = new UnsafeBuffer();
    private final UnsafeBuffer keyView = new UnsafeBuffer();
    private final UnsafeBuffer counterIdView = new UnsafeBuffer();
    private final UnsafeBuffer requestIdView = new UnsafeBuffer();
    private final ReusableBytes reusableCacheId = new ReusableBytes();
    private final ReusableBytes reusableKey = new ReusableBytes();

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableBytes, ReusableBytes, VT> patchValueRequestDetails) {
        throw new UnsupportedOperationException("Patch value is not supported for counter caches");
    }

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
        removeCacheEntryDecoder.wrapCounterId(counterIdView);
        var requestId = removeCacheEntryDecoder.requestId();
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(counterIdView);
        removeCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableBytes, ReusableBytes> removeCacheEntryRequestDetails, DirectBuffer requestIdView) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap each field onto a view (zero-copy), in the order they are encoded.
        removeCacheEntryDecoder.wrapCacheId(cacheIdView);
        removeCacheEntryDecoder.wrapCounterId(counterIdView);
        removeCacheEntryDecoder.wrapRequestId(requestIdView);
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(counterIdView);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy; avoids a String. Wrapped at the same point cacheId() was read.
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        cancelItemRemovalDecoder.wrapCounterId(counterIdView);
        var requestId = cancelItemRemovalDecoder.requestId();
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(counterIdView);
        cancelItemRemovalRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails, DirectBuffer requestIdView) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap each field onto a view (zero-copy), in the order they are encoded.
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        cancelItemRemovalDecoder.wrapCounterId(counterIdView);
        cancelItemRemovalDecoder.wrapRequestId(requestIdView);
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(counterIdView);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableBytes, ReusableBytes, VT> addCacheEntryRequestDetails) {
        addCacheEntryRequestDetails.clear();
        addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var counterValue = addCacheEntryDecoder.initialValue();
        var ttl = addCacheEntryDecoder.ttl();
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String (and its UTF-8 re-encode). Wrapped at the same point cacheId() was read,
        // preserving the read order of the following counterId/requestId var-data fields.
        addCacheEntryDecoder.wrapCacheId(cacheIdView);
        addCacheEntryDecoder.wrapCounterId(counterIdView);
        var requestId = addCacheEntryDecoder.requestId();

        addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        addCacheEntryRequestDetails.getKey().copyFrom(counterIdView);
        addCacheEntryRequestDetails.getValue().copyFrom(counterValue);
        addCacheEntryRequestDetails.setTtl(ttl);
        addCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public <VT extends Reusable> void decodeAddCacheEntryRequest(DirectBuffer buffer, int offset, AddCacheEntryRequestDetails<ReusableBytes, ReusableBytes, VT> addCacheEntryRequestDetails, DirectBuffer requestIdView) {
        addCacheEntryRequestDetails.clear();
        addCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var counterValue = addCacheEntryDecoder.initialValue();
        var ttl = addCacheEntryDecoder.ttl();
        // Wrap the cacheId and requestId var-data onto views (zero-copy) instead of decoding to Strings.
        // Each wrap advances the decoder limit identically to its accessor, preserving read order.
        addCacheEntryDecoder.wrapCacheId(cacheIdView);
        addCacheEntryDecoder.wrapCounterId(counterIdView);
        addCacheEntryDecoder.wrapRequestId(requestIdView);

        addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        addCacheEntryRequestDetails.getKey().copyFrom(counterIdView);
        addCacheEntryRequestDetails.getValue().copyFrom(counterValue);
        addCacheEntryRequestDetails.setTtl(ttl);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableBytes, ReusableBytes> getCacheEntryRequestDetails) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String. Wrapped at the same point cacheId() was read, preserving read order.
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        var requestId = getCacheEntryDecoder.requestId();
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(keyView);
        getCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableBytes, ReusableBytes> getCacheEntryRequestDetails, DirectBuffer requestIdView) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId and requestId var-data onto views (zero-copy) instead of decoding to Strings.
        // Each wrap advances the decoder limit identically to its accessor, preserving read order.
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        getCacheEntryDecoder.wrapKey(keyView);
        getCacheEntryDecoder.wrapRequestId(requestIdView);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(keyView);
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
    public void decodeBulkCacheOperationsRequest(DirectBuffer buffer, int offset, BulkCacheOpsRequestDetails<ReusableBytes, ReusableBytes, ReusableLong> bulkCacheOpsRequestDetails) {

    }

    @Override
    public void decodeIncrementCounterRequest(DirectBuffer buffer, int offset, IncrementCounterRequestDetails<ReusableBytes, ReusableBytes> incrementCounterRequest) {
        incrementCounterRequest.clear();
        incrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = incrementCounterRequestDecoder.amount();
        var ttl = incrementCounterRequestDecoder.ttl();
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String. Wrapped at the same point cacheId() was read, preserving read order.
        incrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        incrementCounterRequestDecoder.wrapCounterId(counterIdView);
        var requestId = incrementCounterRequestDecoder.requestId();
        incrementCounterRequest.setAmount(amount);
        incrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        incrementCounterRequest.getCounterId().copyFrom(counterIdView);
        incrementCounterRequest.setTtl(ttl);
        incrementCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeIncrementCounterRequest(DirectBuffer buffer, int offset, IncrementCounterRequestDetails<ReusableBytes, ReusableBytes> incrementCounterRequest, DirectBuffer requestIdView) {
        incrementCounterRequest.clear();
        incrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = incrementCounterRequestDecoder.amount();
        var ttl = incrementCounterRequestDecoder.ttl();
        // Wrap each field onto a view (zero-copy), in the order they are encoded.
        incrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        incrementCounterRequestDecoder.wrapCounterId(counterIdView);
        incrementCounterRequestDecoder.wrapRequestId(requestIdView);
        incrementCounterRequest.setAmount(amount);
        incrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        incrementCounterRequest.getCounterId().copyFrom(counterIdView);
        incrementCounterRequest.setTtl(ttl);
    }

    @Override
    public void decodeDecrementCounterRequest(DirectBuffer buffer, int offset, DecrementCounterRequestDetails<ReusableBytes, ReusableBytes> decrementCounterRequest) {
        decrementCounterRequest.clear();
        decrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = decrementCounterRequestDecoder.amount();
        var ttl = decrementCounterRequestDecoder.ttl();
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String. Wrapped at the same point cacheId() was read, preserving read order.
        decrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        decrementCounterRequestDecoder.wrapCounterId(counterIdView);
        var requestId = decrementCounterRequestDecoder.requestId();
        decrementCounterRequest.setAmount(amount);
        decrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        decrementCounterRequest.getCounterId().copyFrom(counterIdView);
        decrementCounterRequest.setTtl(ttl);
        decrementCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeDecrementCounterRequest(DirectBuffer buffer, int offset, DecrementCounterRequestDetails<ReusableBytes, ReusableBytes> decrementCounterRequest, DirectBuffer requestIdView) {
        decrementCounterRequest.clear();
        decrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = decrementCounterRequestDecoder.amount();
        var ttl = decrementCounterRequestDecoder.ttl();
        // Wrap each field onto a view (zero-copy), in the order they are encoded.
        decrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        decrementCounterRequestDecoder.wrapCounterId(counterIdView);
        decrementCounterRequestDecoder.wrapRequestId(requestIdView);
        decrementCounterRequest.setAmount(amount);
        decrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        decrementCounterRequest.getCounterId().copyFrom(counterIdView);
        decrementCounterRequest.setTtl(ttl);
    }

    @Override
    public void decodeSetCounterRequest(DirectBuffer buffer, int offset, SetCounterRequestDetails<ReusableBytes, ReusableBytes> setCounterRequest) {
        setCounterRequest.clear();
        setCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var counterValue = setCounterRequestDecoder.counterValue();
        var ttl = setCounterRequestDecoder.ttl();
        // Wrap the cacheId var-data zero-copy and copy its bytes straight into the owning reusable,
        // avoiding a String. Wrapped at the same point cacheId() was read, preserving read order.
        setCounterRequestDecoder.wrapCacheId(cacheIdView);
        setCounterRequestDecoder.wrapCounterId(counterIdView);
        var requestId = setCounterRequestDecoder.requestId();
        setCounterRequest.setCounterValue(counterValue);
        setCounterRequest.getCacheId().copyFrom(cacheIdView);
        setCounterRequest.getCounterId().copyFrom(counterIdView);
        setCounterRequest.setTtl(ttl);
        setCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeSetCounterRequest(DirectBuffer buffer, int offset, SetCounterRequestDetails<ReusableBytes, ReusableBytes> setCounterRequest, DirectBuffer requestIdView) {
        setCounterRequest.clear();
        setCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var counterValue = setCounterRequestDecoder.counterValue();
        var ttl = setCounterRequestDecoder.ttl();
        // Wrap each field onto a view (zero-copy), in the order they are encoded.
        setCounterRequestDecoder.wrapCacheId(cacheIdView);
        setCounterRequestDecoder.wrapCounterId(counterIdView);
        setCounterRequestDecoder.wrapRequestId(requestIdView);
        setCounterRequest.setCounterValue(counterValue);
        setCounterRequest.getCacheId().copyFrom(cacheIdView);
        setCounterRequest.getCounterId().copyFrom(counterIdView);
        setCounterRequest.setTtl(ttl);
    }

    private final GetAllTimersDecoder getAllTimersDecoder = new GetAllTimersDecoder();

    @Override
    public void decodeGetAllTimersRequest(DirectBuffer buffer, int offset, GetAllTimersRequestDetails getAllTimersRequestDetails) {
        getAllTimersRequestDetails.clear();
        getAllTimersDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        getAllTimersDecoder.wrapRequestId(requestIdView);
        getAllTimersRequestDetails.requestId().wrapRequestId(requestIdView);
    }
}
