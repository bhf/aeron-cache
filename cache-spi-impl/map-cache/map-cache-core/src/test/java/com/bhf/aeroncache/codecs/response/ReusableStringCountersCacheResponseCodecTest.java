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
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Round-trips the single-frame responses produced by {@link ReusableStringCountersCacheResponseEncoder}
 * back through {@link ReusableStringCountersCacheResponseDecoder}, including the counter-specific results.
 */
@DisplayName("ReusableStringCountersCacheResponseEncoder")
class ReusableStringCountersCacheResponseCodecTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "counter-cache-1";
    private static final String KEY = "counter-1";

    private final ReusableStringCountersCacheResponseEncoder encoder = new ReusableStringCountersCacheResponseEncoder();
    private final ReusableStringCountersCacheResponseDecoder decoder = new ReusableStringCountersCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("counter cache created response round-trips cache id, request id and status")
    void cacheCreatedRoundTrips() {
        var result = new CreateCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCreationResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new CreateCacheResult<>(new ReusableString());
        decoder.decodeCacheCreated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("add counter response round-trips cache id, counter id, request id and status")
    void addCounterRoundTrips() {
        var result = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeAddCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeAddCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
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
        var decoded = new GetCacheEntryResult<>(new ReusableString(), new ReusableString(), SupplierUtils.longSupplier.get());
        decoder.decodeGetCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(77L, decoded.getEntryValue().value());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("increment counter response round-trips the new counter value")
    void incrementRoundTrips() {
        var result = new IncrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setCounterValue(15L);

        encoder.encodeIncrementResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new IncrementCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeIncrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(15L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("decrement counter response round-trips the new counter value")
    void decrementRoundTrips() {
        var result = new DecrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setCounterValue(8L);

        encoder.encodeDecrementResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new DecrementCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeDecrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(8L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("set counter response round-trips the counter value")
    void setRoundTrips() {
        var result = new SetCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setCounterValue(100L);

        encoder.encodeSetCounterResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new SetCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeSetCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(100L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("increment response echoes the request id written from the view, with no String on the result")
    void incrementRoundTripsWritingRequestIdFromView() {
        var result = new IncrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setCounterValue(15L);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeIncrementResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new IncrementCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeIncrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(15L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("decrement response echoes the request id written from the view, with no String on the result")
    void decrementRoundTripsWritingRequestIdFromView() {
        var result = new DecrementCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setCounterValue(8L);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeDecrementResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new DecrementCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeDecrementCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(8L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("set counter response echoes the request id written from the view, with no String on the result")
    void setRoundTripsWritingRequestIdFromView() {
        var result = new SetCounterResult<>(new ReusableString(), ReusableString.build(KEY));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setCounterValue(100L);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeSetCounterResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new SetCounterResult<>(new ReusableString(), new ReusableString());
        decoder.decodeSetCounterResponse(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(100L, decoded.getCounterValue());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove counter response round-trips cache id, counter id, request id and status")
    void removeRoundTrips() {
        var result = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeRemoveCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryRemoved(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter item removal cancelled response round-trips cache id, counter id and status")
    void cancelRoundTrips() {
        var result = new CancelItemRemovalResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeItemRemovalCancelled(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, buffer);
        var decoded = new CancelItemRemovalResult<>(new ReusableString(), new ReusableString());
        decoder.decodeItemRemovalCancelled(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove counter response echoes the request id written from the view, with no String on the result")
    void removeRoundTripsWritingRequestIdFromView() {
        var result = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeRemoveCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, requestIdView, buffer);
        var decoded = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryRemoved(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter item removal cancelled response echoes the request id written from the view, with no String on the result")
    void cancelRoundTripsWritingRequestIdFromView() {
        var result = new CancelItemRemovalResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeItemRemovalCancelled(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, requestIdView, buffer);
        var decoded = new CancelItemRemovalResult<>(new ReusableString(), new ReusableString());
        decoder.decodeItemRemovalCancelled(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache cleared response round-trips cache id, request id and status")
    void clearedRoundTrips() {
        var result = new ClearCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCleared(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new ClearCacheResult<>(new ReusableString());
        decoder.decodeCacheCleared(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache deleted response round-trips cache id, request id and status")
    void deletedRoundTrips() {
        var result = new DeleteCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeDeleteCache(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new DeleteCacheResult<>(new ReusableString());
        decoder.decodeCacheDeleted(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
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
        var decoded = new CacheUnsubscribeResult<>(new ReusableString());
        decoder.decodeCacheUnsubscribeResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache stats response round-trips each cache's counters")
    void statsRoundTrips() {
        var result = new CacheStatsResult<ReusableString>();
        result.setRequestId(REQUEST_ID);
        var stats = new CacheStats<>(ReusableString.build(CACHE_ID));
        stats.addedCount = 9;
        stats.removedCount = 4;
        stats.clearedCount = 2;
        stats.size = 5;
        result.getStats().add(stats);

        encoder.encodeCacheStatsResult(result, buffer);
        var decoded = new CacheStatsResult<ReusableString>();
        decoder.decodeAllCacheStatsResult(buffer, 0, decoded);

        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(1, decoded.getStats().size());
        var decodedStats = decoded.getStats().get(0);
        assertEquals(CACHE_ID, decodedStats.getCacheId().value());
        assertEquals(9, decodedStats.addedCount);
        assertEquals(4, decodedStats.removedCount);
        assertEquals(2, decodedStats.clearedCount);
        assertEquals(5, decodedStats.size);
    }

    @Test
    @DisplayName("counter cache created response echoes the request id written from the view, with no String on the result")
    void createdRoundTripsWritingRequestIdFromView() {
        var result = new CreateCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheCreationResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new CreateCacheResult<>(new ReusableString());
        decoder.decodeCacheCreated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache cleared response echoes the request id written from the view, with no String on the result")
    void clearedRoundTripsWritingRequestIdFromView() {
        var result = new ClearCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheCleared(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new ClearCacheResult<>(new ReusableString());
        decoder.decodeCacheCleared(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache deleted response echoes the request id written from the view, with no String on the result")
    void deletedRoundTripsWritingRequestIdFromView() {
        var result = new DeleteCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeDeleteCache(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new DeleteCacheResult<>(new ReusableString());
        decoder.decodeCacheDeleted(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache hash response echoes the request id written from the view, with no String on the result")
    void hashRoundTripsWritingRequestIdFromView() {
        var result = new GetCacheHashResult<>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setHash(987654321L);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheHashResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new GetCacheHashResult<>(new ReusableString());
        decoder.decodeCacheHashResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(987654321L, decoded.getHash());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter unsubscribe response echoes the request id written from the view, with no String on the result")
    void unsubscribeRoundTripsWritingRequestIdFromView() {
        var result = new CacheUnsubscribeResult<>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheUnsubscribeResponse(result, requestIdView, buffer);
        var decoded = new CacheUnsubscribeResult<>(new ReusableString());
        decoder.decodeCacheUnsubscribeResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("counter cache stats response echoes the request id written from the view, with no String on the result")
    void statsRoundTripsWritingRequestIdFromView() {
        var result = new CacheStatsResult<ReusableString>();
        var stats = new CacheStats<>(ReusableString.build(CACHE_ID));
        stats.addedCount = 9;
        stats.removedCount = 4;
        stats.clearedCount = 2;
        stats.size = 5;
        result.getStats().add(stats);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheStatsResult(result, requestIdView, buffer);
        var decoded = new CacheStatsResult<ReusableString>();
        decoder.decodeAllCacheStatsResult(buffer, 0, decoded);

        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(1, decoded.getStats().size());
        assertEquals(CACHE_ID, decoded.getStats().get(0).getCacheId().value());
    }
}
