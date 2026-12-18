package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import lombok.extern.log4j.Log4j2;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.ringbuffer.RingBuffer;

import java.util.ArrayList;
import java.util.List;

import static com.bhf.aeroncache.models.CacheRequestMessageTypes.*;

/**
 * An {@link InboundCacheRequestSource} which reads cache requests encoded in an internal format from a
 * {@link RingBuffer} and publishes them to the cluster via the cache and counter ops publishers.
 */
@Log4j2
public class RingBufferInboundCacheRequestSource implements InboundCacheRequestSource {

    private final RingBuffer rb;
    private final ClusterMessagePublisher<String, String, String> cacheOpsPublisher;
    private final ClusterMessagePublisher<String, String, Long> counterOpsPublisher;
    private final MessageHandler handler = this::onMessage;

    public RingBufferInboundCacheRequestSource(RingBuffer rb,
                                               ClusterMessagePublisher<String, String, String> cacheOpsPublisher,
                                               ClusterMessagePublisher<String, String, Long> counterOpsPublisher) {
        this.rb = rb;
        this.cacheOpsPublisher = cacheOpsPublisher;
        this.counterOpsPublisher = counterOpsPublisher;
    }

    @Override
    public int poll() {
        return rb.read(handler);
    }

    private void onMessage(int msgTypeId, MutableDirectBuffer buffer, int index, int length) {
        log.debug("Got msg ID " + msgTypeId + " at index " + index + ", length=" + length);

        switch (msgTypeId) {
            case CREATE_CACHE_MSG_ID -> handleCreateCache(buffer, index, cacheOpsPublisher);
            case ADD_CACHE_ENTRY_MSG_ID -> handleAddCacheEntry(buffer, index, cacheOpsPublisher);
            case GET_CACHE_ENTRY_MSG_ID -> handleGetCacheEntry(buffer, index, cacheOpsPublisher);
            case CLEAR_CACHE_MSG_ID -> handleClearCache(buffer, index, cacheOpsPublisher);
            case DELETE_CACHE_MSG_ID -> handleDeleteCache(buffer, index, cacheOpsPublisher);
            case GET_CACHE_ENTRIES_MSG_ID -> handleGetCacheEntries(buffer, index, cacheOpsPublisher);
            case GET_CACHE_HASH_MSG_ID -> handleGetCacheHash(buffer, index, cacheOpsPublisher);
            case SUBSCRIBE_TO_CACHE_MSG_ID -> handleSubscribeToCache(buffer, index, cacheOpsPublisher);
            case UNSUBSCRIBE_TO_CACHE_MSG_ID -> handleUnsubscribeToCache(buffer, index, cacheOpsPublisher);
            case GET_CACHE_STATS_MSG_ID -> handleGetCacheStats(buffer, index, cacheOpsPublisher);
            case GET_TIMERS_MSG_ID -> handleGetAllTimers(buffer, index, cacheOpsPublisher);
            case REMOVE_CACHE_ENTRY_MSG_ID -> handleRemoveCacheEntry(buffer, index, cacheOpsPublisher);
            case CANCEL_CACHE_ITEM_REMOVAL_MSG_ID -> handleCancelItemRemoval(buffer, index, cacheOpsPublisher);
            case PATCH_CACHE_ENTRY_MSG_ID -> handlePatchValue(buffer, index, cacheOpsPublisher);
            case BULK_OPS_MSG_ID -> handleBulkOps(buffer, index, cacheOpsPublisher);

            case CREATE_COUNTER_CACHE_MSG_ID -> handleCreateCache(buffer, index, counterOpsPublisher);
            case ADD_COUNTER_ENTRY_MSG_ID -> handleAddCounterCacheEntry(buffer, index, counterOpsPublisher);
            case GET_COUNTER_ENTRY_MSG_ID -> handleGetCacheEntry(buffer, index, counterOpsPublisher);
            case CLEAR_COUNTER_CACHE_MSG_ID -> handleClearCache(buffer, index, counterOpsPublisher);
            case DELETE_COUNTER_CACHE_MSG_ID -> handleDeleteCache(buffer, index, counterOpsPublisher);
            case GET_COUNTER_ENTRIES_MSG_ID -> handleGetCacheEntries(buffer, index, counterOpsPublisher);
            case GET_COUNTER_HASH_MSG_ID -> handleGetCacheHash(buffer, index, counterOpsPublisher);
            case SUBSCRIBE_TO_COUNTER_CACHE_MSG_ID -> handleSubscribeToCache(buffer, index, counterOpsPublisher);
            case UNSUBSCRIBE_TO_COUNTER_CACHE_MSG_ID -> handleUnsubscribeToCache(buffer, index, counterOpsPublisher);
            case GET_COUNTER_STATS_MSG_ID -> handleGetCacheStats(buffer, index, counterOpsPublisher);
            case REMOVE_COUNTER_ENTRY_MSG_ID -> handleRemoveCacheEntry(buffer, index, counterOpsPublisher);
            case CANCEL_COUNTER_ITEM_REMOVAL_MSG_ID -> handleCancelItemRemoval(buffer, index, counterOpsPublisher);
            case INCREMENT_COUNTER_ENTRY_MSG_ID -> handleIncrementCounter(buffer, index, counterOpsPublisher);
            case DECREMENT_COUNTER_ENTRY_MSG_ID -> handleDecrementCounter(buffer, index, counterOpsPublisher);
            case SET_COUNTER_ENTRY_MSG_ID -> handleSetCounter(buffer, index, counterOpsPublisher);
            default -> log.warn("Got unknown msgType: {} processing inbound client cache requests", msgTypeId);
        }
    }

    private <BV> void handleBulkOps(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var opCount = buffer.getInt(cumulativeReadPosition);
        cumulativeReadPosition += 4;
        List<CacheOperationRequest> operations = new ArrayList<>();

        for (int i = 0; i < opCount; i++) {
            var opRequestId = buffer.getStringUtf8(cumulativeReadPosition);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);

            var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);

            var key = buffer.getStringUtf8(cumulativeReadPosition);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);

            var value = buffer.getStringUtf8(cumulativeReadPosition);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);

            var ttl = buffer.getLong(cumulativeReadPosition);
            cumulativeReadPosition += 8;

            var counterValue = buffer.getLong(cumulativeReadPosition);
            cumulativeReadPosition += 8;

            var ordinal = buffer.getInt(cumulativeReadPosition);
            var opType = BulkOperationType.values()[ordinal];
            cumulativeReadPosition += 4;

            CacheOperationRequest r = new CacheOperationRequest(opType, ttl, counterValue, opRequestId, cacheId, key, value);
            operations.add(r);
        }

        BulkCacheOpsRequest request = new BulkCacheOpsRequest(requestId, operations);
        cacheOpsPublisher.sendBulkOperationsRequest(requestId, request);
    }

    private <BV> void handleRemoveCacheEntry(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("REMOVE CACHE ENTRY Request has ID " + requestId + ", cache ID " + cacheId + ", remove key=" + key);
        cacheOpsPublisher.removeCacheEntry(requestId, cacheId, key);
    }

    private <BV> void handleCancelItemRemoval(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("CANCEL ITEM REMOVAL Request has ID " + requestId + ", cache ID " + cacheId + ", key=" + key);
        cacheOpsPublisher.cancelItemRemoval(requestId, cacheId, key);
    }

    private <BV> void handleGetCacheStats(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        log.debug("GET CACHE STATS Request has ID " + requestId);
        cacheOpsPublisher.getAllCacheStats(requestId);
    }

    private <BV> void handleGetAllTimers(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        log.debug("GET ALL TIMERS Request has ID " + requestId);
        cacheOpsPublisher.getAllTimers(requestId);
    }

    private <BV> void handleUnsubscribeToCache(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("UNSUBSCRIBE CACHE Request has ID " + requestId + ", on cache ID " + cacheId);
        cacheOpsPublisher.sendCacheUnsubscribe(requestId, cacheId);
    }

    private <BV> void handleSubscribeToCache(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);

        var cacheIdCount = buffer.getInt(cumulativeReadPosition);
        cumulativeReadPosition += 4;

        List<String> cacheIds = new ArrayList<>();
        for (int i = 0; i < cacheIdCount; i++) {
            var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
            cacheIds.add(cacheId);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);
        }

        boolean sendSnapshot = buffer.getByte(cumulativeReadPosition) == (byte) 1;
        cumulativeReadPosition += 1;

        List<String> keys = new ArrayList<>(cacheIdCount);
        for (int i = 0; i < cacheIdCount; i++) {
            var key = buffer.getStringUtf8(cumulativeReadPosition);
            keys.add(key.isEmpty() ? null : key);
            cumulativeReadPosition += (buffer.getInt(cumulativeReadPosition) + 4);
        }

        List<SubscriptionMode> modes = new ArrayList<>(cacheIdCount);
        for (int i = 0; i < cacheIdCount; i++) {
            modes.add(buffer.getByte(cumulativeReadPosition) == (byte) 1 ? SubscriptionMode.PATCH : SubscriptionMode.FULL);
            cumulativeReadPosition += 1;
        }

        log.debug("SUBSCRIBE CACHE Request has ID " + requestId + ", on cache IDs " + cacheIds + ", keys " + keys + ", modes " + modes);
        cacheOpsPublisher.sendCacheSubscribe(requestId, cacheIds, keys, modes, sendSnapshot);
    }

    private <BV> void handleGetCacheEntries(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("GET CACHE ENTRIES Request has ID " + requestId + ", on cache ID " + cacheId);
        cacheOpsPublisher.getCacheEntries(requestId, cacheId);
    }

    private <BV> void handleGetCacheHash(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("GET CACHE HASH Request has ID " + requestId + ", on cache ID " + cacheId);
        cacheOpsPublisher.getCacheHash(requestId, cacheId);
    }

    private <BV> void handleDeleteCache(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("DELETE CACHE Request has ID " + requestId + ", to delete cache ID " + cacheId);
        cacheOpsPublisher.deleteCache(requestId, cacheId);
    }

    private <BV> void handleClearCache(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cacheId = buffer.getStringUtf8(index + buffer.getInt(index) + 4);
        log.debug("CLEAR CACHE Request has ID " + requestId + ", to clear on cache ID " + cacheId);
        cacheOpsPublisher.clearCache(requestId, cacheId);
    }

    private <BV> void handleGetCacheEntry(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("GET CACHE ENTRY Request has ID " + requestId + ", on cache ID " + cacheId + ", to get key=" + key);
        cacheOpsPublisher.getCacheEntry(requestId, cacheId, key);
    }

    private void handleAddCacheEntry(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, String> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var value = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var ttl = buffer.getLong(cumulativeReadPosition);
        log.debug("ADD CACHE ENTRY Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", value=" + value+", ttl="+ttl);
        cacheOpsPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    private void handlePatchValue(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, String> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var value = buffer.getStringUtf8(cumulativeReadPosition);
        log.debug("PATCH CACHE ENTRY Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", value=" + value);
        cacheOpsPublisher.patchValue(requestId, cacheId, key, value);
    }

    private <BV> void handleCreateCache(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, BV> cacheOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cacheId = buffer.getStringUtf8(index + buffer.getInt(index) + 4);
        log.debug("CREATE CACHE Request has ID " + requestId + ", on cache ID " + cacheId);
        cacheOpsPublisher.sendCreateCache(requestId, cacheId);
    }

    private void handleAddCounterCacheEntry(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, Long> counterOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var value = buffer.getLong(cumulativeReadPosition);
        cumulativeReadPosition+=8;
        var ttl = buffer.getLong(cumulativeReadPosition);
        log.debug("ADD CACHE ENTRY Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", value=" + value+", ttl="+ttl);
        counterOpsPublisher.addCacheEntry(requestId, cacheId, key, value, ttl);
    }

    private void handleIncrementCounter(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, Long> counterOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var amount = buffer.getLong(cumulativeReadPosition);
        cumulativeReadPosition += 8;
        var ttl = buffer.getLong(cumulativeReadPosition);
        log.debug("INCREMENT COUNTER Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", amount=" + amount + ", ttl=" + ttl);
        counterOpsPublisher.incrementCounter(requestId, cacheId, key, amount, ttl);
    }

    private void handleDecrementCounter(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, Long> counterOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var amount = buffer.getLong(cumulativeReadPosition);
        cumulativeReadPosition += 8;
        var ttl = buffer.getLong(cumulativeReadPosition);
        log.debug("DECREMENT COUNTER Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", amount=" + amount + ", ttl=" + ttl);
        counterOpsPublisher.decrementCounter(requestId, cacheId, key, amount, ttl);
    }

    private void handleSetCounter(MutableDirectBuffer buffer, int index, ClusterMessagePublisher<String, String, Long> counterOpsPublisher) {
        var requestId = buffer.getStringUtf8(index);
        var cumulativeReadPosition = index + (buffer.getInt(index) + 4);
        var cacheId = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var key = buffer.getStringUtf8(cumulativeReadPosition);
        cumulativeReadPosition += buffer.getInt(cumulativeReadPosition) + 4;
        var value = buffer.getLong(cumulativeReadPosition);
        cumulativeReadPosition += 8;
        var ttl = buffer.getLong(cumulativeReadPosition);
        log.debug("SET COUNTER Request has ID " + requestId + ", on cache ID " + cacheId + ", key=" + key + ", value=" + value + ", ttl=" + ttl);
        counterOpsPublisher.setCounter(requestId, cacheId, key, value, ttl);
    }
}
