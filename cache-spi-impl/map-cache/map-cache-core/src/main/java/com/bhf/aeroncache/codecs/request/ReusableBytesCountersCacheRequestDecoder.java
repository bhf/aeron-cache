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

    @Override
    public <VT extends Reusable> void decodePatchValueRequest(DirectBuffer buffer, int offset, PatchValueRequestDetails<ReusableBytes, ReusableBytes, VT> patchValueRequestDetails) {
        throw new UnsupportedOperationException("Patch value is not supported for counter caches");
    }

    @Override
    public void decodeGetCreateCacheRequestDetails(DirectBuffer buffer, int offset, CreateCacheRequestDetails<ReusableBytes> createCacheRequestDetails) {
        createCacheRequestDetails.clear();
        createCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = createCacheDecoder.cacheId();
        createCacheRequestDetails.getCacheId().copyFrom(cacheId);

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
            cacheSubscribeRequestDetails.addSubscription(op.cacheId(), op.key(), mode);
        }

        var requestId = cacheSubscriptionRequestDecoder.requestId();
        cacheSubscribeRequestDetails.setSendSnapshot(shouldSendInitialState);
        cacheSubscribeRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeClearCacheRequest(DirectBuffer buffer, int offset, ClearCacheRequestDetails<ReusableBytes> clearCacheRequestDetails) {
        clearCacheRequestDetails.clear();
        clearCacheDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = clearCacheDecoder.cacheId();
        var requestId = clearCacheDecoder.requestId();
        clearCacheRequestDetails.getCacheId().copyFrom(cacheId);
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
        var key = removeCacheEntryDecoder.counterId();
        var requestId = removeCacheEntryDecoder.requestId();
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(key);
        removeCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeRemoveCacheEntryRequest(DirectBuffer buffer, int offset, RemoveCacheEntryRequestDetails<ReusableBytes, ReusableBytes> removeCacheEntryRequestDetails, DirectBuffer requestIdView) {
        removeCacheEntryRequestDetails.clear();
        removeCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap cacheId and requestId onto views (zero-copy); counterId stays a String copy. Preserves read
        // order (cacheId, counterId, requestId).
        removeCacheEntryDecoder.wrapCacheId(cacheIdView);
        var key = removeCacheEntryDecoder.counterId();
        removeCacheEntryDecoder.wrapRequestId(requestIdView);
        removeCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        removeCacheEntryRequestDetails.getKey().copyFrom(key);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId var-data zero-copy; avoids a String. Wrapped at the same point cacheId() was read.
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        var key = cancelItemRemovalDecoder.counterId();
        var requestId = cancelItemRemovalDecoder.requestId();
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(key);
        cancelItemRemovalRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeCancelItemRemovalRequest(DirectBuffer buffer, int offset, CancelItemRemovalRequestDetails<ReusableBytes, ReusableBytes> cancelItemRemovalRequestDetails, DirectBuffer requestIdView) {
        cancelItemRemovalRequestDetails.clear();
        cancelItemRemovalDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap cacheId and requestId onto views (zero-copy); counterId stays a String copy. Preserves read
        // order (cacheId, counterId, requestId).
        cancelItemRemovalDecoder.wrapCacheId(cacheIdView);
        var key = cancelItemRemovalDecoder.counterId();
        cancelItemRemovalDecoder.wrapRequestId(requestIdView);
        cancelItemRemovalRequestDetails.getCacheId().copyFrom(cacheIdView);
        cancelItemRemovalRequestDetails.getKey().copyFrom(key);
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
        var key = addCacheEntryDecoder.counterId();
        var requestId = addCacheEntryDecoder.requestId();

        addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        addCacheEntryRequestDetails.getKey().copyFrom(key);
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
        var key = addCacheEntryDecoder.counterId();
        addCacheEntryDecoder.wrapRequestId(requestIdView);

        addCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        addCacheEntryRequestDetails.getKey().copyFrom(key);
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
        var key = getCacheEntryDecoder.key();
        var requestId = getCacheEntryDecoder.requestId();
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(key);
        getCacheEntryRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheEntryRequest(DirectBuffer buffer, int offset, GetCacheEntryRequestDetails<ReusableBytes, ReusableBytes> getCacheEntryRequestDetails, DirectBuffer requestIdView) {
        getCacheEntryRequestDetails.clear();
        getCacheEntryDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        // Wrap the cacheId and requestId var-data onto views (zero-copy) instead of decoding to Strings.
        // Each wrap advances the decoder limit identically to its accessor, preserving read order.
        getCacheEntryDecoder.wrapCacheId(cacheIdView);
        var key = getCacheEntryDecoder.key();
        getCacheEntryDecoder.wrapRequestId(requestIdView);
        getCacheEntryRequestDetails.getCacheId().copyFrom(cacheIdView);
        getCacheEntryRequestDetails.getKey().copyFrom(key);
    }

    @Override
    public void decodeGetAllCacheEntriesRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableBytes> getAllCacheEntriesRequestDetails) {
        getAllCacheEntriesRequestDetails.clear();
        getAllCacheEntriesDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getAllCacheEntriesDecoder.cacheId();
        var requestId = getAllCacheEntriesDecoder.requestId();
        getAllCacheEntriesRequestDetails.getCacheId().copyFrom(cacheId);
        getAllCacheEntriesRequestDetails.setRequestId(requestId);
    }

    @Override
    public void decodeGetCacheHashRequest(DirectBuffer buffer, int offset, GetAllCacheEntriesRequestDetails<ReusableBytes> getCacheHashRequestDetails) {
        getCacheHashRequestDetails.clear();
        getCacheHashDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var cacheId = getCacheHashDecoder.cacheId();
        var requestId = getCacheHashDecoder.requestId();
        getCacheHashRequestDetails.getCacheId().copyFrom(cacheId);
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
        var cacheId = deleteCacheDecoder.cacheId();
        var requestId = deleteCacheDecoder.requestId();
        deleteCacheRequestDetails.getCacheId().copyFrom(cacheId);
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
        var cacheId = cacheUnsubscribeRequestDecoder.cacheId();
        var requestId = cacheUnsubscribeRequestDecoder.requestId();
        cacheUnsubscribeRequestDetails.getCacheId().clear();
        cacheUnsubscribeRequestDetails.getCacheId().copyFrom(cacheId);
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
        var counterId = incrementCounterRequestDecoder.counterId();
        var requestId = incrementCounterRequestDecoder.requestId();
        incrementCounterRequest.setAmount(amount);
        incrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        incrementCounterRequest.getCounterId().copyFrom(counterId);
        incrementCounterRequest.setTtl(ttl);
        incrementCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeIncrementCounterRequest(DirectBuffer buffer, int offset, IncrementCounterRequestDetails<ReusableBytes, ReusableBytes> incrementCounterRequest, DirectBuffer requestIdView) {
        incrementCounterRequest.clear();
        incrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = incrementCounterRequestDecoder.amount();
        var ttl = incrementCounterRequestDecoder.ttl();
        // Wrap cacheId and requestId onto views (zero-copy); counterId stays a String copy. Each wrap/read
        // advances the decoder limit identically to its accessor, preserving read order (cacheId, counterId, requestId).
        incrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        var counterId = incrementCounterRequestDecoder.counterId();
        incrementCounterRequestDecoder.wrapRequestId(requestIdView);
        incrementCounterRequest.setAmount(amount);
        incrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        incrementCounterRequest.getCounterId().copyFrom(counterId);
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
        var counterId = decrementCounterRequestDecoder.counterId();
        var requestId = decrementCounterRequestDecoder.requestId();
        decrementCounterRequest.setAmount(amount);
        decrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        decrementCounterRequest.getCounterId().copyFrom(counterId);
        decrementCounterRequest.setTtl(ttl);
        decrementCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeDecrementCounterRequest(DirectBuffer buffer, int offset, DecrementCounterRequestDetails<ReusableBytes, ReusableBytes> decrementCounterRequest, DirectBuffer requestIdView) {
        decrementCounterRequest.clear();
        decrementCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var amount = decrementCounterRequestDecoder.amount();
        var ttl = decrementCounterRequestDecoder.ttl();
        // Wrap cacheId and requestId onto views (zero-copy); counterId stays a String copy. Each wrap/read
        // advances the decoder limit identically to its accessor, preserving read order (cacheId, counterId, requestId).
        decrementCounterRequestDecoder.wrapCacheId(cacheIdView);
        var counterId = decrementCounterRequestDecoder.counterId();
        decrementCounterRequestDecoder.wrapRequestId(requestIdView);
        decrementCounterRequest.setAmount(amount);
        decrementCounterRequest.getCacheId().copyFrom(cacheIdView);
        decrementCounterRequest.getCounterId().copyFrom(counterId);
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
        var counterId = setCounterRequestDecoder.counterId();
        var requestId = setCounterRequestDecoder.requestId();
        setCounterRequest.setCounterValue(counterValue);
        setCounterRequest.getCacheId().copyFrom(cacheIdView);
        setCounterRequest.getCounterId().copyFrom(counterId);
        setCounterRequest.setTtl(ttl);
        setCounterRequest.setRequestId(requestId);
    }

    @Override
    public void decodeSetCounterRequest(DirectBuffer buffer, int offset, SetCounterRequestDetails<ReusableBytes, ReusableBytes> setCounterRequest, DirectBuffer requestIdView) {
        setCounterRequest.clear();
        setCounterRequestDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var counterValue = setCounterRequestDecoder.counterValue();
        var ttl = setCounterRequestDecoder.ttl();
        // Wrap cacheId and requestId onto views (zero-copy); counterId stays a String copy. Each wrap/read
        // advances the decoder limit identically to its accessor, preserving read order (cacheId, counterId, requestId).
        setCounterRequestDecoder.wrapCacheId(cacheIdView);
        var counterId = setCounterRequestDecoder.counterId();
        setCounterRequestDecoder.wrapRequestId(requestIdView);
        setCounterRequest.setCounterValue(counterValue);
        setCounterRequest.getCacheId().copyFrom(cacheIdView);
        setCounterRequest.getCounterId().copyFrom(counterId);
        setCounterRequest.setTtl(ttl);
    }

    private final GetAllTimersDecoder getAllTimersDecoder = new GetAllTimersDecoder();

    @Override
    public void decodeGetAllTimersRequest(DirectBuffer buffer, int offset, GetAllTimersRequestDetails getAllTimersRequestDetails) {
        getAllTimersRequestDetails.clear();
        getAllTimersDecoder.wrapAndApplyHeader(buffer, offset, headerDecoder);
        var requestId = getAllTimersDecoder.requestId();
        getAllTimersRequestDetails.setRequestId(requestId);
    }
}
