package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.CacheEntryUpdateResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.models.results.CancelItemRemovalResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.models.results.PatchValueResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Round-trips the single-frame responses produced by {@link ReusableStringCacheResponseEncoder} back
 * through {@link ReusableStringCacheResponseDecoder}, asserting status, ids and payload survive.
 */
@DisplayName("ReusableStringCacheResponseEncoder")
class ReusableStringCacheResponseCodecTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "cache-1";
    private static final String KEY = "key-1";
    private static final String VALUE = "value-1";

    private final ReusableStringCacheResponseEncoder encoder = new ReusableStringCacheResponseEncoder();
    private final ReusableStringCacheResponseDecoder decoder = new ReusableStringCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("cache created response round-trips cache id, request id and status")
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
    @DisplayName("add cache entry response round-trips cache id, key, request id and status")
    void addEntryRoundTrips() {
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
    @DisplayName("add cache entry response echoes the request id written from the view, with no String on the result")
    void addEntryRoundTripsWritingRequestIdFromView() {
        // Arrange - the direct add path leaves the result's String request id unset; the request id
        // is supplied by a buffer wrapped onto the original request's bytes.
        var result = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        // Act
        encoder.encodeAddCacheEntryResult(ReusableString.build(CACHE_ID), ReusableString.build(KEY), result, requestIdView, buffer);
        var decoded = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeAddCacheEntryResult(buffer, 0, decoded);

        // Assert - request id survives and the other fields decode, proving var-data order is intact
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("get cache entry response round-trips cache id, key, value and status")
    void getEntryRoundTrips() {
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build(KEY), ReusableString.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheEntryResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new GetCacheEntryResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeGetCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(VALUE, decoded.getEntryValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("get cache entry response echoes the request id written from the view, with no String on the result")
    void getEntryRoundTripsWritingRequestIdFromView() {
        // Arrange - the direct get path leaves the result's String request id unset; the request id
        // is supplied by a buffer wrapped onto the original request's bytes.
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build(KEY), ReusableString.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        // Act
        encoder.encodeCacheEntryResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new GetCacheEntryResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeGetCacheEntryResult(buffer, 0, decoded);

        // Assert - request id survives and the other fields decode, proving var-data order is intact
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(VALUE, decoded.getEntryValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("patch value response round-trips cache id, key, request id and status")
    void patchValueRoundTrips() {
        var result = new PatchValueResult<>(new ReusableString(), ReusableString.build(KEY), ReusableString.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodePatchValueResult(ReusableString.build(CACHE_ID), result, buffer);
        var decoded = new PatchValueResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodePatchValueResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("patch value response echoes the request id written from the view, with no String on the result")
    void patchValueRoundTripsWritingRequestIdFromView() {
        // Arrange - the direct patch path leaves the result's String request id unset; the request id
        // is supplied by a buffer wrapped onto the original request's bytes.
        var result = new PatchValueResult<>(new ReusableString(), ReusableString.build(KEY), ReusableString.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        // Act
        encoder.encodePatchValueResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new PatchValueResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodePatchValueResult(buffer, 0, decoded);

        // Assert - request id survives and the other fields decode, proving var-data order is intact
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove cache entry response round-trips cache id, key, request id and status")
    void removeEntryRoundTrips() {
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
    @DisplayName("item removal cancelled response round-trips cache id, key, request id and status")
    void itemRemovalCancelledRoundTrips() {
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
    @DisplayName("remove response echoes the request id written from the view, with no String on the result")
    void removeEntryRoundTripsWritingRequestIdFromView() {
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
    @DisplayName("item removal cancelled response echoes the request id written from the view, with no String on the result")
    void itemRemovalCancelledRoundTripsWritingRequestIdFromView() {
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
    @DisplayName("cache cleared response round-trips cache id, request id and status")
    void cacheClearedRoundTrips() {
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
    @DisplayName("cache deleted response round-trips cache id, request id and status")
    void cacheDeletedRoundTrips() {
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
    @DisplayName("unsubscribe response round-trips cache id, request id and status")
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
    @DisplayName("entry update response round-trips cache id, key, value and request id")
    void entryUpdatedRoundTrips() {
        var result = new AddCacheEntryResult<>(ReusableString.build(CACHE_ID), ReusableString.build(KEY));
        result.setRequestId(REQUEST_ID);

        encoder.encodeEntryUpdated(ReusableString.build(KEY), ReusableString.build(VALUE), result, buffer);
        var decoded = new CacheEntryUpdateResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryUpdated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(VALUE, decoded.getValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
    }

    @Test
    @DisplayName("cache stats response round-trips each cache's counters")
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
        var decoded = new CacheStatsResult<ReusableString>();
        decoder.decodeAllCacheStatsResult(buffer, 0, decoded);

        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getOperationStatus());
        assertEquals(1, decoded.getStats().size());
        var decodedStats = decoded.getStats().get(0);
        assertEquals(CACHE_ID, decodedStats.getCacheId().value());
        assertEquals(5, decodedStats.addedCount);
        assertEquals(2, decodedStats.removedCount);
        assertEquals(1, decodedStats.clearedCount);
        assertEquals(3, decodedStats.size);
    }

    @Test
    @DisplayName("cache created response echoes the request id written from the view, with no String on the result")
    void cacheCreatedRoundTripsWritingRequestIdFromView() {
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
    @DisplayName("cache cleared response echoes the request id written from the view, with no String on the result")
    void cacheClearedRoundTripsWritingRequestIdFromView() {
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
    @DisplayName("cache deleted response echoes the request id written from the view, with no String on the result")
    void cacheDeletedRoundTripsWritingRequestIdFromView() {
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
    @DisplayName("cache hash response echoes the request id written from the view, with no String on the result")
    void cacheHashRoundTripsWritingRequestIdFromView() {
        var result = new GetCacheHashResult<>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setHash(123456789L);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeCacheHashResult(ReusableString.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new GetCacheHashResult<>(new ReusableString());
        decoder.decodeCacheHashResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(123456789L, decoded.getHash());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("unsubscribe response echoes the request id written from the view, with no String on the result")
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
    @DisplayName("cache stats response echoes the request id written from the view, with no String on the result")
    void cacheStatsRoundTripsWritingRequestIdFromView() {
        var result = new CacheStatsResult<ReusableString>();
        var stats = new CacheStats<>(ReusableString.build(CACHE_ID));
        stats.addedCount = 5;
        stats.removedCount = 2;
        stats.clearedCount = 1;
        stats.size = 3;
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
