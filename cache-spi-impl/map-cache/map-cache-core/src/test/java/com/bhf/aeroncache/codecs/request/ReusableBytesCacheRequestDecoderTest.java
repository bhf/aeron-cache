package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.AddCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.BulkCacheOpsRequestDetails;
import com.bhf.aeroncache.models.requests.CacheSubscriptionRequestDetails;
import com.bhf.aeroncache.models.requests.CancelItemRemovalRequestDetails;
import com.bhf.aeroncache.models.requests.CreateCacheRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllCacheEntriesRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllTimersRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.PatchValueRequestDetails;
import com.bhf.aeroncache.models.requests.RemoveCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the backend buffer-backed decoder reads the unchanged SBE wire format. Requests are encoded
 * by the standard (String) client encoder - the external contract - and decoded by
 * {@link ReusableBytesCacheRequestDecoder} into {@link ReusableBytes}; the decoded content must match
 * the originals. This also exercises the zero-copy {@code wrapKey}/{@code wrapEntryValue} path and its
 * field-order invariant.
 */
@DisplayName("ReusableBytesCacheRequestDecoder reads the String wire format")
class ReusableBytesCacheRequestDecoderTest {

    private static final String REQUEST_ID = "req-1";
    private static final String CACHE_ID = "cache-1";
    private static final String KEY = "key-1";
    private static final String VALUE = "{\"a\":1,\"b\":\"caf\u00e9\"}"; // includes a multi-byte char

    private final ReusableStringCacheRequestEncoder encoder = new ReusableStringCacheRequestEncoder();
    private final ReusableBytesCacheRequestDecoder decoder = new ReusableBytesCacheRequestDecoder();

    private MutableDirectBuffer buffer;

    private static ReusableString rs(String value) {
        return ReusableString.build(value);
    }

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    @Test
    @DisplayName("create round-trips cache id and request id")
    void createRoundTrips() {
        // Arrange + Act
        encoder.encodeCreateCacheRequest(REQUEST_ID, rs(CACHE_ID), buffer);
        var details = new CreateCacheRequestDetails<>(new ReusableBytes());
        decoder.decodeGetCreateCacheRequestDetails(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("add round-trips every field, decoding key/value zero-copy")
    void addRoundTrips() {
        // Arrange + Act
        encoder.encodeAddCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), rs(VALUE), 42L, buffer);
        var details = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        decoder.decodeAddCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(VALUE, ((ReusableBytes) details.getValue()).asString());
        assertEquals(42L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("add with request-id view wraps the id zero-copy and keeps key/value field order")
    void addWithRequestIdViewPreservesOrder() {
        // Arrange
        encoder.encodeAddCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), rs(VALUE), 42L, buffer);
        var details = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodeAddCacheEntryRequest(buffer, 0, details, requestIdView);

        // Assert - request id wrapped onto the view; key/value still decode in order
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(VALUE, ((ReusableBytes) details.getValue()).asString());
        assertEquals(42L, details.getTtl());
    }

    @Test
    @DisplayName("get round-trips cache id and key")
    void getRoundTrips() {
        // Arrange + Act
        encoder.encodeGetCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), buffer);
        var details = new GetCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeGetCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get wraps the request id onto the view while decoding cache id and key zero-copy in order")
    void getWrapsRequestIdViewAndPreservesFieldOrder() {
        // Arrange
        encoder.encodeGetCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), buffer);
        var details = new GetCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodeGetCacheEntryRequest(buffer, 0, details, requestIdView);

        // Assert - the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        // every other var-data field still decodes correctly, proving the wraps preserve read order
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
    }

    @Test
    @DisplayName("reusing the decoder across get requests does not leak stale cache id bytes")
    void getReuseDoesNotLeakStaleCacheId() {
        // Arrange - a long cache id first, then a shorter one through the same decoder
        encoder.encodeGetCacheEntry(REQUEST_ID, rs("a-much-longer-cache-id"), rs(KEY), buffer);
        var first = new GetCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeGetCacheEntryRequest(buffer, 0, first);

        var buffer2 = new ExpandableArrayBuffer();
        encoder.encodeGetCacheEntry(REQUEST_ID, rs("c2"), rs(KEY), buffer2);
        var second = new GetCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());

        // Act
        decoder.decodeGetCacheEntryRequest(buffer2, 0, second);

        // Assert - the second decode's cache id is exactly "c2", with no trailing bytes from the first
        assertEquals("c2", second.getCacheId().asString());
        assertEquals(2, ((ReusableBytes) second.getCacheId()).length());
        assertEquals("a-much-longer-cache-id", first.getCacheId().asString());
    }

    @Test
    @DisplayName("patch round-trips cache id, key and value")
    void patchRoundTrips() {
        // Arrange + Act
        encoder.encodePatchValue(REQUEST_ID, rs(CACHE_ID), rs(KEY), rs(VALUE), buffer);
        var details = new PatchValueRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        decoder.decodePatchValueRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(VALUE, ((ReusableBytes) details.getValue()).asString());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("patch wraps the request id onto the view while decoding cache id, key and value zero-copy in order")
    void patchWrapsRequestIdViewAndPreservesFieldOrder() {
        // Arrange
        encoder.encodePatchValue(REQUEST_ID, rs(CACHE_ID), rs(KEY), rs(VALUE), buffer);
        var details = new PatchValueRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodePatchValueRequest(buffer, 0, details, requestIdView);

        // Assert - the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        // every other var-data field still decodes correctly, proving the wraps preserve read order
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(VALUE, ((ReusableBytes) details.getValue()).asString());
    }

    @Test
    @DisplayName("remove round-trips cache id, key and request id")
    void removeRoundTrips() {
        // Arrange + Act
        encoder.encodeRemoveCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("remove wraps the request id onto the view while decoding cache id zero-copy in order")
    void removeWrapsRequestIdViewAndPreservesFieldOrder() {
        encoder.encodeRemoveCacheEntry(REQUEST_ID, rs(CACHE_ID), rs(KEY), buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details, requestIdView);

        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
    }

    @Test
    @DisplayName("reusing the decoder across requests does not leak stale key/value bytes")
    void reuseAcrossRequestsIsClean() {
        // Arrange - a long value first, then a short one through the same decoder
        encoder.encodeAddCacheEntry(REQUEST_ID, rs(CACHE_ID), rs("a-long-key-value"), rs("a-long-json-value-here"), 1L, buffer);
        var first = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        decoder.decodeAddCacheEntryRequest(buffer, 0, first);

        var buffer2 = new ExpandableArrayBuffer();
        encoder.encodeAddCacheEntry(REQUEST_ID, rs(CACHE_ID), rs("k"), rs("v"), 1L, buffer2);
        var second = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());

        // Act
        decoder.decodeAddCacheEntryRequest(buffer2, 0, second);

        // Assert
        assertEquals("k", second.getKey().asString());
        assertEquals("v", ((ReusableBytes) second.getValue()).asString());
    }

    @Test
    @DisplayName("reusing the decoder across requests does not leak stale cache id bytes")
    void reuseDoesNotLeakStaleCacheId() {
        // Arrange - a long cache id first, then a shorter one through the same decoder
        encoder.encodeAddCacheEntry(REQUEST_ID, rs("a-much-longer-cache-id"), rs(KEY), rs(VALUE), 1L, buffer);
        var first = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
        decoder.decodeAddCacheEntryRequest(buffer, 0, first);

        var buffer2 = new ExpandableArrayBuffer();
        encoder.encodeAddCacheEntry(REQUEST_ID, rs("c2"), rs(KEY), rs(VALUE), 1L, buffer2);
        var second = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());

        // Act
        decoder.decodeAddCacheEntryRequest(buffer2, 0, second);

        // Assert - the second decode's cache id is exactly "c2", with no trailing bytes from the first
        assertEquals("c2", second.getCacheId().asString());
        assertEquals(2, ((ReusableBytes) second.getCacheId()).length());
        assertEquals("a-much-longer-cache-id", first.getCacheId().asString());
    }

    @Test
    @DisplayName("bulk operations round-trip every operation in order")
    void bulkRoundTrips() {
        // Arrange
        var op1 = new CacheOperationRequest(BulkOperationType.ADD_ITEM, 10L, 0L, "op-1", CACHE_ID, KEY, VALUE);
        var op2 = new CacheOperationRequest(BulkOperationType.REMOVE_ITEM, 0L, 0L, "op-2", "cache-2", "key-2", "value-2");
        BulkOpsRequest request = new BulkCacheOpsRequest(REQUEST_ID, List.of(op1, op2));

        // Act
        encoder.encodeBulkOperations(REQUEST_ID, request, buffer);
        var details = new BulkCacheOpsRequestDetails<>(SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);
        decoder.decodeBulkCacheOperationsRequest(buffer, 0, details);

        // Assert
        assertEquals(REQUEST_ID, details.getRequestId());
        var operations = details.getOperations();
        assertEquals(2, operations.size());
        assertEquals(CACHE_ID, operations.get(0).getCacheId().asString());
        assertEquals(KEY, operations.get(0).getKey().asString());
        assertEquals(VALUE, operations.get(0).getValue().asString());
        assertEquals("cache-2", operations.get(1).getCacheId().asString());
        assertEquals("key-2", operations.get(1).getKey().asString());
        assertEquals("value-2", operations.get(1).getValue().asString());
    }

    @Test
    @DisplayName("cancel wraps the request id onto the view and keeps cache id and key")
    void cancelWrapsRequestIdViewAndPreservesFieldOrder() {
        encoder.encodeCancelItemRemoval(REQUEST_ID, rs(CACHE_ID), rs(KEY), buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeCancelItemRemovalRequest(buffer, 0, details, requestIdView);

        assertEquals(REQUEST_ID, requestIdView.getStringWithoutLengthUtf8(0, requestIdView.capacity()));
        assertEquals(CACHE_ID, details.getCacheId().asString());
        assertEquals(KEY, details.getKey().asString());
    }

    @Test
    @DisplayName("subscribe round-trips each cache id, key and mode, with no key for a whole-cache subscription")
    void subscribeRoundTrips() {
        encoder.encodeCacheSubscribe(REQUEST_ID, List.of(rs("cache-a"), rs("cache-b"), rs("c")),
                Arrays.asList(rs("key-a"), null, rs("k")),
                List.of(SubscriptionMode.FULL, SubscriptionMode.PATCH, SubscriptionMode.FULL), true, buffer);
        var details = new CacheSubscriptionRequestDetails<>(SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);

        decoder.decodeCacheSubscriptionRequest(buffer, 0, details);
        // The details must hold copies: the message buffer is reused once the request has been decoded.
        buffer.setMemory(0, buffer.capacity(), (byte) 0);

        assertEquals(REQUEST_ID, details.getRequestId());
        assertTrue(details.isSendSnapshot());
        assertEquals(List.of("cache-a", "cache-b", "c"), details.getCacheId().stream().map(ReusableBytes::asString).toList());
        assertEquals("key-a", details.getSubscriptionKey().get(0).asString());
        assertNull(details.getSubscriptionKey().get(1));
        assertEquals("k", details.getSubscriptionKey().get(2).asString());
        assertEquals(List.of(SubscriptionMode.FULL, SubscriptionMode.PATCH, SubscriptionMode.FULL), details.getSubscriptionMode());
    }

    @Test
    @DisplayName("get entries, get timers and bulk keep the request id as bytes")
    void batchedRequestsKeepRequestIdAsBytes() {
        var entries = new GetAllCacheEntriesRequestDetails<>(new ReusableBytes());
        encoder.encodeGetCacheEntries(REQUEST_ID, rs(CACHE_ID), buffer);
        decoder.decodeGetAllCacheEntriesRequest(buffer, 0, entries);
        var timers = new GetAllTimersRequestDetails();
        encoder.encodeGetAllTimers(REQUEST_ID, buffer);
        decoder.decodeGetAllTimersRequest(buffer, 0, timers);
        var bulk = new BulkCacheOpsRequestDetails<>(SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);
        encoder.encodeBulkOperations(REQUEST_ID, new BulkCacheOpsRequest(REQUEST_ID, List.of()), buffer);
        decoder.decodeBulkCacheOperationsRequest(buffer, 0, bulk);

        assertEquals(CACHE_ID, entries.getCacheId().asString());
        for (var requestId : List.of(entries.requestId(), timers.requestId(), bulk.requestId())) {
            assertTrue(requestId.isByteBacked());
            assertEquals(REQUEST_ID, requestId.getRequestId());
        }
    }
}
