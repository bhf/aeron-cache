package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;

import java.util.List;

/**
 * Round-trips {@link RegularStringCountersCacheRequestEncoder} (which encodes straight from {@link String}
 * and {@link Long}) against {@link ReusableStringCountersCacheRequestDecoder}.
 */
@DisplayName("RegularStringCountersCacheRequestEncoder")
class RegularStringCountersCacheRequestCodecTest extends AbstractCountersCacheRequestCodecTest {

    private final RegularStringCountersCacheRequestEncoder encoder = new RegularStringCountersCacheRequestEncoder();

    @Override
    protected int encodeCreate(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeCreateCacheRequest(requestId, cacheId, b);
    }

    @Override
    protected int encodeAdd(String requestId, String cacheId, String key, long value, long ttl, MutableDirectBuffer b) {
        return encoder.encodeAddCacheEntry(requestId, cacheId, key, value, ttl, b);
    }

    @Override
    protected int encodeGet(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeGetCacheEntry(requestId, cacheId, key, b);
    }

    @Override
    protected int encodeClear(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeClearCache(requestId, cacheId, b);
    }

    @Override
    protected int encodeDelete(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeDeleteCache(requestId, cacheId, b);
    }

    @Override
    protected int encodeRemove(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeRemoveCacheEntry(requestId, cacheId, key, b);
    }

    @Override
    protected int encodeCancel(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeCancelItemRemoval(requestId, cacheId, key, b);
    }

    @Override
    protected int encodeGetEntries(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeGetCacheEntries(requestId, cacheId, b);
    }

    @Override
    protected int encodeGetCacheHash(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeGetCacheHash(requestId, cacheId, b);
    }

    @Override
    protected int encodeIncrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b) {
        return encoder.encodeIncrementCounterRequest(requestId, cacheId, counterId, amount, ttl, b);
    }

    @Override
    protected int encodeDecrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b) {
        return encoder.encodeDecrementCounterRequest(requestId, cacheId, counterId, amount, ttl, b);
    }

    @Override
    protected int encodeSet(String requestId, String cacheId, String counterId, long counterValue, long ttl, MutableDirectBuffer b) {
        return encoder.encodeSetCounterRequest(requestId, cacheId, counterId, counterValue, ttl, b);
    }

    @Override
    protected int encodeSubscribe(String requestId, List<String> cacheIds, List<String> keys,
                                  List<SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer b) {
        return encoder.encodeCacheSubscribe(requestId, cacheIds, keys, modes, sendSnapshot, b);
    }

    @Override
    protected int encodeUnsubscribe(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeCacheUnsubscribe(requestId, cacheId, b);
    }

    @Override
    protected int encodeGetAllStats(String requestId, MutableDirectBuffer b) {
        return encoder.encodeGetAllCacheStats(requestId, b);
    }

    @Override
    protected int encodeGetAllTimers(String requestId, MutableDirectBuffer b) {
        return encoder.encodeGetAllTimers(requestId, b);
    }

    @Override
    protected int encodeBulk(String requestId, BulkOpsRequest request, MutableDirectBuffer b) {
        return encoder.encodeBulkOperations(requestId, request, b);
    }
}
