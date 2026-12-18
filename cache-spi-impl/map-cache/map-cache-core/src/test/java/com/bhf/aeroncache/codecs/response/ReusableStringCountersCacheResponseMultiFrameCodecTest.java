package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.TimerType;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-trips the batched, consumer-driven responses of {@link ReusableStringCountersCacheResponseEncoder}:
 * all counter entries, pending timers and counter subscriptions. Each batch is decoded on the spot (the
 * test data fits in one batch).
 */
@DisplayName("ReusableStringCountersCacheResponseEncoder batched responses")
class ReusableStringCountersCacheResponseMultiFrameCodecTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "counter-cache-1";

    private final ReusableStringCountersCacheResponseEncoder encoder = new ReusableStringCountersCacheResponseEncoder();
    private final ReusableStringCountersCacheResponseDecoder decoder = new ReusableStringCountersCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    private static ReusableLong counter(long value) {
        var reusable = new ReusableLong();
        reusable.copyFrom(value);
        return reusable;
    }

    @Test
    @DisplayName("all counter entries response round-trips every counter value in a single batch")
    void allCounterEntriesRoundTrips() {
        // Arrange
        var result = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableLong>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);
        result.setHash(0xBEEFL);
        result.getValues().put(ReusableString.build("k1"), counter(11L));
        result.getValues().put(ReusableString.build("k2"), counter(22L));

        var decoded = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableLong>(new ReusableString());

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
        assertTrue(decoded.isEndOfBatch());
        assertEquals(0xBEEFL, decoded.getHash());
        assertEquals(2, decoded.getValues().size());
        assertEquals(11L, decoded.getValues().get(ReusableString.build("k1")).value());
        assertEquals(22L, decoded.getValues().get(ReusableString.build("k2")).value());
    }

    @Test
    @DisplayName("counter cache hash result round-trips status, hash, cache id and request id")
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
    @DisplayName("all timers response round-trips every counter timer in a single batch")
    void allTimersRoundTrips() {
        // Arrange
        var result = new AllTimersResult<ReusableString, ReusableString>();
        result.setOperationStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEndOfBatch(true);
        var timer = new TimerDetails<>(ReusableString.build(CACHE_ID), ReusableString.build("k1"));
        timer.timerType = TimerType.COUNTER;
        timer.deadline = 5_000L;
        result.getTimers().add(timer);

        var decoded = new AllTimersResult<ReusableString, ReusableString>();

        // Act
        encoder.encodeAllTimersResult(result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                decoder.decodeAllTimersResult(frame, 0, decoded);
            }
        });

        // Assert
        assertEquals(1, decoded.getTimers().size());
        assertEquals(CACHE_ID, decoded.getTimers().get(0).getCacheId().value());
        assertEquals("k1", decoded.getTimers().get(0).getKey().value());
        assertEquals(TimerType.COUNTER, decoded.getTimers().get(0).timerType);
        assertEquals(5_000L, decoded.getTimers().get(0).deadline);
        assertEquals(REQUEST_ID, decoded.getRequestId());
    }

    @Test
    @DisplayName("counter subscription response round-trips every counter value, sorted by key")
    void counterSubscriptionRoundTrips() {
        // Arrange
        var result = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableLong>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEob(true);
        result.entries = new HashMap<>();
        result.entries.put(ReusableString.build("k1"), counter(100L));
        result.entries.put(ReusableString.build("k2"), counter(200L));

        var decoded = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableLong>(new ReusableString());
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
        assertTrue(decoded.isEob());
        assertEquals(2, decoded.getEntries().size());
        assertEquals(100L, decoded.getEntries().get(ReusableString.build("k1")).value());
        assertEquals(200L, decoded.getEntries().get(ReusableString.build("k2")).value());
    }

    @Test
    @DisplayName("empty counter subscription response round-trips as an empty, end-of-batch result")
    void emptyCounterSubscriptionRoundTrips() {
        // Arrange
        var result = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableLong>(ReusableString.build(CACHE_ID));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        result.setEob(true);
        result.entries = new HashMap<>();

        var decoded = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableLong>(new ReusableString());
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
