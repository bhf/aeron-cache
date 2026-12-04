package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.consumer.HydratingPublicationConsumer;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
}
