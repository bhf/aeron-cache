package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.messages.AllCacheEntriesResultDecoder;
import com.bhf.aeroncache.messages.AllCounterCacheEntriesResultDecoder;
import com.bhf.aeroncache.messages.MessageHeaderDecoder;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.CacheEntryUpdateResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.models.results.PatchValueResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Proves the backend buffer-backed encoder emits the unchanged SBE wire format on the egress side.
 * Responses are encoded from {@link ReusableBytes} results by {@link ReusableBytesCacheResponseEncoder}
 * and decoded by the standard (String) client decoder {@link ReusableStringCacheResponseDecoder} - the
 * external contract - with the decoded Strings asserted against the originals.
 */
@DisplayName("ReusableBytesCacheResponseEncoder emits the String wire format")
class ReusableBytesCacheResponseEncoderTest {

    private static final String REQUEST_ID = "resp-req-1";
    private static final String CACHE_ID = "cache-1";
    private static final String KEY = "key-1";
    private static final String VALUE = "{\"v\":\"caf\u00e9\"}"; // multi-byte char

    private final ReusableBytesCacheResponseEncoder encoder = new ReusableBytesCacheResponseEncoder();
    private final ReusableStringCacheResponseDecoder decoder = new ReusableStringCacheResponseDecoder();

    private MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("cache created round-trips to a String client")
    void cacheCreatedRoundTrips() {
        var result = new CreateCacheResult<>(new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCreationResult(ReusableBytes.build(CACHE_ID), result, buffer);
        var decoded = new CreateCacheResult<>(new ReusableString());
        decoder.decodeCacheCreated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("add entry round-trips cache id and key to a String client")
    void addEntryRoundTrips() {
        var result = new AddCacheEntryResult<>(new ReusableBytes(), new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeAddCacheEntryResult(ReusableBytes.build(CACHE_ID), ReusableBytes.build(KEY), result, buffer);
        var decoded = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeAddCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("get entry round-trips cache id, key and multi-byte value to a String client")
    void getEntryRoundTrips() {
        var result = new GetCacheEntryResult<>(new ReusableBytes(), ReusableBytes.build(KEY), ReusableBytes.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheEntryResult(ReusableBytes.build(CACHE_ID), result, buffer);
        var decoded = new GetCacheEntryResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeGetCacheEntryResult(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(VALUE, decoded.getEntryValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("patch value response round-trips cache id and key to a String client")
    void patchValueRoundTrips() {
        var result = new PatchValueResult<>(new ReusableBytes(), ReusableBytes.build(KEY), ReusableBytes.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodePatchValueResult(ReusableBytes.build(CACHE_ID), result, buffer);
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
        var result = new PatchValueResult<>(new ReusableBytes(), ReusableBytes.build(KEY), ReusableBytes.build(VALUE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        // Act
        encoder.encodePatchValueResult(ReusableBytes.build(CACHE_ID), result, requestIdView, buffer);
        var decoded = new PatchValueResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodePatchValueResult(buffer, 0, decoded);

        // Assert - request id survives and the other fields decode, proving var-data order is intact
        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getEntryKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove entry round-trips cache id and key to a String client")
    void removeEntryRoundTrips() {
        var result = new RemoveCacheEntryResult<>(new ReusableBytes(), new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeRemoveCacheEntryResult(ReusableBytes.build(CACHE_ID), ReusableBytes.build(KEY), result, buffer);
        var decoded = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryRemoved(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("remove response echoes the request id written from the view, with no String on the result")
    void removeEntryRoundTripsWritingRequestIdFromView() {
        var result = new RemoveCacheEntryResult<>(new ReusableBytes(), new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        var requestIdView = new UnsafeBuffer(REQUEST_ID.getBytes(StandardCharsets.UTF_8));

        encoder.encodeRemoveCacheEntryResult(ReusableBytes.build(CACHE_ID), ReusableBytes.build(KEY), result, requestIdView, buffer);
        var decoded = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryRemoved(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("cache cleared round-trips to a String client")
    void cacheClearedRoundTrips() {
        var result = new ClearCacheResult<>(new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeCacheCleared(ReusableBytes.build(CACHE_ID), result, buffer);
        var decoded = new ClearCacheResult<>(new ReusableString());
        decoder.decodeCacheCleared(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("cache deleted round-trips to a String client")
    void cacheDeletedRoundTrips() {
        var result = new DeleteCacheResult<>(new ReusableBytes());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);

        encoder.encodeDeleteCache(ReusableBytes.build(CACHE_ID), result, buffer);
        var decoded = new DeleteCacheResult<>(new ReusableString());
        decoder.decodeCacheDeleted(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
        assertEquals(CacheOperationStatus.SUCCESS, decoded.getStatus());
    }

    @Test
    @DisplayName("unsubscribe round-trips to a String client")
    void unsubscribeRoundTrips() {
        var result = new CacheUnsubscribeResult<>(ReusableBytes.build(CACHE_ID));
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
    @DisplayName("entry update round-trips cache id, key and multi-byte value to a String client")
    void entryUpdatedRoundTrips() {
        var result = new AddCacheEntryResult<>(ReusableBytes.build(CACHE_ID), ReusableBytes.build(KEY));
        result.setRequestId(REQUEST_ID);

        encoder.encodeEntryUpdated(ReusableBytes.build(KEY), ReusableBytes.build(VALUE), result, buffer);
        var decoded = new CacheEntryUpdateResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryUpdated(buffer, 0, decoded);

        assertEquals(CACHE_ID, decoded.getCacheId().value());
        assertEquals(KEY, decoded.getKey().value());
        assertEquals(VALUE, decoded.getValue().value());
        assertEquals(REQUEST_ID, decoded.getRequestId());
    }

    @Test
    @DisplayName("all entries are sent in key order across frames, for key-values and counters")
    void allEntriesAreSentInKeyOrder() {
        // Arrange: more than one frame, with keys whose byte lengths differ
        var values = new HashMap<ReusableBytes, ReusableBytes>();
        var counters = new HashMap<ReusableBytes, ReusableLong>();
        var expected = new ArrayList<String>();
        for (int i = 0; i < 250; i++) {
            var key = (i % 2 == 0 ? "k" : "cl\u00e9") + i;
            expected.add(key);
            values.put(ReusableBytes.build(key), ReusableBytes.build("v" + i));
            var counter = new ReusableLong();
            counter.set(-i);
            counters.put(ReusableBytes.build(key), counter);
        }
        Collections.sort(expected);
        var result = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableBytes>(new ReusableBytes());
        result.setValues(values);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(REQUEST_ID);
        var counterResult = new GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableLong>(new ReusableBytes());
        counterResult.setValues(counters);
        counterResult.setStatus(CacheOperationStatus.SUCCESS);
        counterResult.setRequestId(REQUEST_ID);
        var sent = new ArrayList<String>();
        var sentCounters = new ArrayList<String>();

        // Act
        encoder.encodeAllCacheEntriesResult(ReusableBytes.build(CACHE_ID), result, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                var frameDecoder = new AllCacheEntriesResultDecoder();
                frameDecoder.wrapAndApplyHeader(frame, 0, new MessageHeaderDecoder());
                for (var item : frameDecoder.items()) {
                    sent.add(item.key() + "=" + item.value());
                }
            }
        });
        new ReusableBytesCountersCacheResponseEncoder().encodeAllCacheEntriesResult(ReusableBytes.build(CACHE_ID), counterResult, buffer, new HydratingPublicationConsumer() {
            @Override
            public void accept(MutableDirectBuffer frame) {
                var frameDecoder = new AllCounterCacheEntriesResultDecoder();
                frameDecoder.wrapAndApplyHeader(frame, 0, new MessageHeaderDecoder());
                for (var item : frameDecoder.items()) {
                    long number = item.counterValue();
                    sentCounters.add(item.key() + "=" + number);
                }
            }
        });

        // Assert
        assertEquals(expected.stream().map(k -> k + "=v" + k.replaceAll("\\D", "")).toList(), sent);
        assertEquals(expected.stream().map(k -> k + "=" + -Long.parseLong(k.replaceAll("\\D", ""))).toList(), sentCounters);
    }
}
