package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.TimerType;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-trips the batched, consumer-driven responses of {@link ReusableStringCacheResponseEncoder}. Each
 * batch is handed to a {@link HydratingPublicationConsumer}; here the consumer decodes the frame on the
 * spot (the test data fits in one batch) so the decode path is exercised too.
 */
@DisplayName("ReusableStringCacheResponseEncoder batched responses")
class ReusableStringCacheResponseMultiFrameCodecTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "cache-1";

    private final ReusableStringCacheResponseEncoder encoder = new ReusableStringCacheResponseEncoder();
    private final ReusableStringCacheResponseDecoder decoder = new ReusableStringCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("all cache entries response round-trips every entry in a single batch")
    void allCacheEntriesRoundTrips() {
        // Arrange
        var result = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);
        result.setHash(0xBEEFL);
        result.getValues().put(ReusableString.build("k1"), ReusableString.build("v1"));
        result.getValues().put(ReusableString.build("k2"), ReusableString.build("v2"));

        var decoded = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableString>(new ReusableString());

        // Act
        encoder.encodeAllCacheEntriesResult(ReusableString.build(CACHE_ID), result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeAllCacheEntriesResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
        assertTrue(decoded.isEndOfBatch());
        assertEquals(0xBEEFL, decoded.getHash());
        assertEquals(2, decoded.getValues().size());
        assertEquals("v1", decoded.getValues().get(ReusableString.build("k1")).value());
        assertEquals("v2", decoded.getValues().get(ReusableString.build("k2")).value());
    }

    @Test
    @DisplayName("empty all cache entries response round-trips as an empty, end-of-batch result")
    void emptyAllCacheEntriesRoundTrips() {
        // Arrange
        var result = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);

        var decoded = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableString>(new ReusableString());

        // Act
        encoder.encodeAllCacheEntriesResult(ReusableString.build(CACHE_ID), result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeAllCacheEntriesResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(0, decoded.getValues().size());
        assertTrue(decoded.isEndOfBatch());
    }

    @Test
    @DisplayName("cache hash result round-trips status, hash, cache id and request id")
    void cacheHashResultRoundTrips() {
        // Arrange
        var result = new GetCacheHashResult<>(new ReusableString());
        result.getCacheId().copyFrom(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setHash(0xDEADBEEFL);

        var decoded = new GetCacheHashResult<>(new ReusableString());

        // Act
        encoder.encodeCacheHashResult(ReusableString.build(CACHE_ID), result, buffer);
        decoder.decodeCacheHashResult(buffer, 0, decoded);

        // Assert
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
        assertEquals(0xDEADBEEFL, decoded.getHash());
    }

    @Test
    @DisplayName("cache hash result round-trips an UNKNOWN_CACHE status")
    void cacheHashResultUnknownCacheRoundTrips() {
        // Arrange
        var result = new GetCacheHashResult<>(new ReusableString());
        result.getCacheId().copyFrom(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.UNKNOWN_CACHE);
        result.setRequestId(REQUEST_ID);

        var decoded = new GetCacheHashResult<>(new ReusableString());

        // Act
        encoder.encodeCacheHashResult(ReusableString.build(CACHE_ID), result, buffer);
        decoder.decodeCacheHashResult(buffer, 0, decoded);

        // Assert
        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, decoded.getStatus());
        assertEquals(0L, decoded.getHash());
    }

    @Test
    @DisplayName("bulk ops response round-trips every operation result in order")
    void bulkOpsRoundTrips() {
        // Arrange
        var result = new BulkCacheOpsResult<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);
        result.addOperationResult(CacheOperationStatus.SUCCESS, "op-1", ReusableString.build(CACHE_ID),
                ReusableString.build("k1"), ReusableString.build("v1"));
        result.addOperationResult(CacheOperationStatus.UNKNOWN_KEY, "op-2", ReusableString.build("cache-2"),
                ReusableString.build("k2"), ReusableString.build("v2"));

        List<CacheOperationResultDetails<ReusableString, ReusableString, ReusableString>> decodedOps = new ArrayList<>();

        // Act
        encoder.encodeBulkOpsResponse(result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                var frameResult = new BulkCacheOpsResult<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
                decoder.decodeBulkCacheOpsResult(frame, 0, frameResult);
                decodedOps.addAll(frameResult.getOperations());
            }
        });

        // Assert
        assertEquals(2, decodedOps.size());
        assertEquals("op-1", decodedOps.get(0).getRequestId());
        assertEquals(CACHE_ID, decodedOps.get(0).getCacheId().value());
        assertEquals("k1", decodedOps.get(0).getKey().value());
        assertEquals(CacheOperationStatus.SUCCESS, decodedOps.get(0).getOperationStatus());
        assertEquals("op-2", decodedOps.get(1).getRequestId());
        assertEquals(CacheOperationStatus.UNKNOWN_KEY, decodedOps.get(1).getOperationStatus());
    }

    @Test
    @DisplayName("all timers response round-trips every timer in a single batch")
    void allTimersRoundTrips() {
        // Arrange
        var result = new AllTimersResult<ReusableString, ReusableString>();
        result.setOperationStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);
        var cacheTimer = new TimerDetails<>(ReusableString.build(CACHE_ID), ReusableString.build("k1"));
        cacheTimer.timerType = TimerType.CACHE;
        cacheTimer.deadline = 1_000L;
        var counterTimer = new TimerDetails<>(ReusableString.build("cache-2"), ReusableString.build("k2"));
        counterTimer.timerType = TimerType.COUNTER;
        counterTimer.deadline = 2_000L;
        result.getTimers().add(cacheTimer);
        result.getTimers().add(counterTimer);

        var decoded = new AllTimersResult<ReusableString, ReusableString>();

        // Act
        encoder.encodeAllTimersResult(result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeAllTimersResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getOperationStatus());
        assertTrue(decoded.isEndOfBatch());
        assertEquals(2, decoded.getTimers().size());
        assertEquals(CACHE_ID, decoded.getTimers().get(0).getCacheId().value());
        assertEquals("k1", decoded.getTimers().get(0).getKey().value());
        assertEquals(TimerType.CACHE, decoded.getTimers().get(0).timerType);
        assertEquals(1_000L, decoded.getTimers().get(0).deadline);
        assertEquals(TimerType.COUNTER, decoded.getTimers().get(1).timerType);
        assertEquals(2_000L, decoded.getTimers().get(1).deadline);
    }

    @Test
    @DisplayName("empty all timers response round-trips as an empty, end-of-batch result")
    void emptyAllTimersRoundTrips() {
        // Arrange
        var result = new AllTimersResult<ReusableString, ReusableString>();
        result.setOperationStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);

        var decoded = new AllTimersResult<ReusableString, ReusableString>();

        // Act
        encoder.encodeAllTimersResult(result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeAllTimersResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(0, decoded.getTimers().size());
        assertTrue(decoded.isEndOfBatch());
    }

    @Test
    @DisplayName("cache subscription response round-trips every entry, sorted by key")
    void cacheSubscriptionRoundTrips() {
        // Arrange: the encoder resolves values by their string key, which needs the stored-key-equals
        // semantics of Agrona's Object2ObjectHashMap (ReusableString.equals accepts a String).
        var result = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEob(true);
        result.entries = SupplierUtils.mapSupplier.get();
        result.entries.put(ReusableString.build("k1"), ReusableString.build("v1"));
        result.entries.put(ReusableString.build("k2"), ReusableString.build("v2"));

        var decoded = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        Comparator<ReusableString> keyComparator = Comparator.comparing(ReusableString::value);

        // Act
        encoder.encodeCacheSubscriptionResult(result, buffer, keyComparator, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeCacheSubscribeResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
        assertTrue(decoded.isEob());
        assertEquals(2, decoded.getEntries().size());
        assertEquals("v1", decoded.getEntries().get(ReusableString.build("k1")).value());
        assertEquals("v2", decoded.getEntries().get(ReusableString.build("k2")).value());
    }

    @Test
    @DisplayName("empty cache subscription response round-trips as an empty, end-of-batch result")
    void emptyCacheSubscriptionRoundTrips() {
        // Arrange
        var result = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEob(true);
        result.entries = SupplierUtils.mapSupplier.get();

        var decoded = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        Comparator<ReusableString> keyComparator = Comparator.comparing(ReusableString::value);

        // Act
        encoder.encodeCacheSubscriptionResult(result, buffer, keyComparator, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeCacheSubscribeResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertTrue(decoded.isEob());
        assertEquals(0, decoded.getEntries().size());
    }
}
