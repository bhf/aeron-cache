package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.models.results.CancelItemRemovalResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.DecrementCounterResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.IncrementCounterResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.models.results.SetCounterResult;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Round-trips the single-frame counter responses produced by
 * {@link ReusableStringCountersCacheResponseEncoder} (the exact wire bytes a gateway receives from the
 * cluster) through the new zero-copy {@link ReusableBytesCountersCacheResponseDecoder}, asserting the
 * buffer-backed id/key fields and the counter values survive.
 */
@DisplayName("ReusableBytesCountersCacheResponseDecoder")
class ReusableBytesCountersCacheResponseCodecTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "counter-cache-1";
    private static final String KEY = "counter-1";

    private final ReusableStringCountersCacheResponseEncoder encoder = new ReusableStringCountersCacheResponseEncoder();
    private final ReusableBytesCountersCacheResponseDecoder decoder = new ReusableBytesCountersCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("add counter response round-trips cache id, key, request id and status")
    void addEntryRoundTrips() {
        var result = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeAddCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new AddCacheEntryResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeAddCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getEntryKey().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("get counter response round-trips the counter value")
    void getCounterRoundTrips() {
        var value = new ReusableLong();
        value.copyFrom(77L);
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build(KEY), value);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheEntryResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new GetCacheEntryResult<>(new ReusableBytes(), new ReusableBytes(), SupplierUtils.longSupplier.get());
        decoder.decodeGetCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getEntryKey().asString());
        assertEquals(77L, decoded.getEntryValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("increment counter response round-trips cache id, key, value, request id and status")
    void incrementRoundTrips() {
        var result = new IncrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setCounterValue(15L);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeIncrementResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new IncrementCounterResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeIncrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getKey().asString());
        assertEquals(15L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("decrement counter response round-trips cache id, key, value, request id and status")
    void decrementRoundTrips() {
        var result = new DecrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setCounterValue(8L);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeDecrementResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new DecrementCounterResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeDecrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getKey().asString());
        assertEquals(8L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("set counter response round-trips cache id, key, value, request id and status")
    void setCounterRoundTrips() {
        var result = new SetCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setCounterValue(100L);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeSetCounterResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new SetCounterResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeSetCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getKey().asString());
        assertEquals(100L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove counter response round-trips cache id, key, request id and status")
    void removeEntryRoundTrips() {
        var result = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeRemoveCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new RemoveCacheEntryResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeCacheEntryRemoved(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getKey().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter item removal cancelled response round-trips cache id, key, request id and status")
    void itemRemovalCancelledRoundTrips() {
        var result = new CancelItemRemovalResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeItemRemovalCancelled(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new CancelItemRemovalResult<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeItemRemovalCancelled(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(KEY, decoded.getKey().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache created response round-trips cache id, request id and status")
    void cacheCreatedRoundTrips() {
        var result = new CreateCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCreationResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new CreateCacheResult<>(new ReusableBytes());
        decoder.decodeCacheCreated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache cleared response round-trips cache id, request id and status")
    void cacheClearedRoundTrips() {
        var result = new ClearCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCleared(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new ClearCacheResult<>(new ReusableBytes());
        decoder.decodeCacheCleared(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache deleted response round-trips cache id, request id and status")
    void cacheDeletedRoundTrips() {
        var result = new DeleteCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeDeleteCache(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new DeleteCacheResult<>(new ReusableBytes());
        decoder.decodeCacheDeleted(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache hash response round-trips cache id, hash, request id and status")
    void cacheHashRoundTrips() {
        var result = new GetCacheHashResult<>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setHash(987654321L);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheHashResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new GetCacheHashResult<>(new ReusableBytes());
        decoder.decodeCacheHashResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(987654321L, decoded.getHash());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter unsubscribe response round-trips cache id, request id and status")
    void unsubscribeRoundTrips() {
        var result = new CacheUnsubscribeResult<>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheUnsubscribeResponse(result, buffer);
        var decoded = new CacheUnsubscribeResult<>(new ReusableBytes());
        decoder.decodeCacheUnsubscribeResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().asString());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache stats response round-trips each cache's counters")
    void cacheStatsRoundTrips() {
        var result = new CacheStatsResult<ReusableString>();
        result.setRequestId(REQUEST_ID);
        var stats = new CacheStats<>(ReusableString.build(CACHE_ID));
        stats.addedCount = 5;
        stats.removedCount = 2;
        stats.clearedCount = 1;
        stats.size = 3;
        result.getStats().add(stats);

        encoder.encodeCacheStatsResult(result, buffer);
        var decoded = new CacheStatsResult<ReusableBytes>();
        decoder.decodeAllCacheStatsResult(buffer, 0, decoded);

        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getOperationStatus());
        assertEquals(1, decoded.getStats().size());
        var decodedStats = decoded.getStats().get(0);
        assertEquals(CACHE_ID, decodedStats.getCacheId().asString());
        assertEquals(5, decodedStats.addedCount);
        assertEquals(2, decodedStats.removedCount);
        assertEquals(1, decodedStats.clearedCount);
        assertEquals(3, decodedStats.size);
    }
}
