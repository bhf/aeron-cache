package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;

import java.util.List;

/**
 * Round-trips {@link ReusableStringCountersCacheRequestEncoder} against
 * {@link ReusableStringCountersCacheRequestDecoder}.
 */
@DisplayName("ReusableStringCountersCacheRequestEncoder")
class ReusableStringCountersCacheRequestCodecTest extends AbstractCountersCacheRequestCodecTest {

    private final ReusableStringCountersCacheRequestEncoder encoder = new ReusableStringCountersCacheRequestEncoder();

    private static ReusableString rs(String value) {
        return value == null ? null : ReusableString.build(value);
    }

    private static ReusableLong rl(long value) {
        var reusable = new ReusableLong();
        reusable.copyFrom(value);
        return reusable;
    }

    @Override
    protected int encodeCreate(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeCreateCacheRequest(requestId, rs(cacheId), b);
    }

    @Override
    protected int encodeAdd(String requestId, String cacheId, String key, long value, long ttl, MutableDirectBuffer b) {
        return encoder.encodeAddCacheEntry(requestId, rs(cacheId), rs(key), rl(value), ttl, b);
    }

    @Override
    protected int encodeGet(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeGetCacheEntry(requestId, rs(cacheId), rs(key), b);
    }

    @Override
    protected int encodeClear(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeClearCache(requestId, rs(cacheId), b);
    }

    @Override
    protected int encodeDelete(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeDeleteCache(requestId, rs(cacheId), b);
    }

    @Override
    protected int encodeRemove(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeRemoveCacheEntry(requestId, rs(cacheId), rs(key), b);
    }

    @Override
    protected int encodeCancel(String requestId, String cacheId, String key, MutableDirectBuffer b) {
        return encoder.encodeCancelItemRemoval(requestId, rs(cacheId), rs(key), b);
    }

    @Override
    protected int encodeGetEntries(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeGetCacheEntries(requestId, rs(cacheId), b);
    }

    @Override
    protected int encodeGetCacheHash(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeGetCacheHash(requestId, rs(cacheId), b);
    }

    @Override
    protected int encodeIncrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b) {
        return encoder.encodeIncrementCounterRequest(requestId, rs(cacheId), rs(counterId), amount, ttl, b);
    }

    @Override
    protected int encodeDecrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b) {
        return encoder.encodeDecrementCounterRequest(requestId, rs(cacheId), rs(counterId), amount, ttl, b);
    }

    @Override
    protected int encodeSet(String requestId, String cacheId, String counterId, long counterValue, long ttl, MutableDirectBuffer b) {
        return encoder.encodeSetCounterRequest(requestId, rs(cacheId), rs(counterId), counterValue, ttl, b);
    }

    @Override
    protected int encodeSubscribe(String requestId, List<String> cacheIds, List<String> keys,
                                  List<SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer b) {
        return encoder.encodeCacheSubscribe(requestId, cacheIds.stream().map(ReusableStringCountersCacheRequestCodecTest::rs).toList(),
                keys.stream().map(ReusableStringCountersCacheRequestCodecTest::rs).toList(), modes, sendSnapshot, b);
    }

    @Override
    protected int encodeUnsubscribe(String requestId, String cacheId, MutableDirectBuffer b) {
        return encoder.encodeCacheUnsubscribe(requestId, rs(cacheId), b);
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
