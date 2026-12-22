package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.AddCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.BulkCacheOpsRequestDetails;
import com.bhf.aeroncache.models.requests.CacheSubscriptionRequestDetails;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.requests.CancelItemRemovalRequestDetails;
import com.bhf.aeroncache.models.requests.ClearCacheRequestDetails;
import com.bhf.aeroncache.models.requests.CreateCacheRequestDetails;
import com.bhf.aeroncache.models.requests.DeleteCacheRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllCacheEntriesRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllTimersRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheStatsRequestDetails;
import com.bhf.aeroncache.models.requests.PatchValueRequestDetails;
import com.bhf.aeroncache.models.requests.RemoveCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the string-valued {@link CacheRequestEncoder}s. Every op is encoded by the concrete
 * encoder under test and decoded back with the shared {@link ReusableStringCacheRequestDecoder}; both
 * encoders emit the same wire format, so a single decoder asserts the round trip for all of them.
 * <p>
 * Subclasses bind one encoder and adapt each op to its input type (raw {@link String} for the regular
 * encoder, {@link ReusableString} for the reusable one).
 */
abstract class AbstractStringCacheRequestCodecTest {

    private static final String REQUEST_ID = "req-1";
    private static final String CACHE_ID = "cache-1";
    private static final String KEY = "key-1";
    private static final String VALUE = "value-1";

    private final ReusableStringCacheRequestDecoder decoder = new ReusableStringCacheRequestDecoder();

    protected MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    protected abstract int encodeCreate(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeAdd(String requestId, String cacheId, String key, String value, long ttl, MutableDirectBuffer b);

    protected abstract int encodeGet(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodeClear(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeDelete(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeRemove(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodeCancel(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodePatch(String requestId, String cacheId, String key, String value, MutableDirectBuffer b);

    protected abstract int encodeGetEntries(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeGetCacheHash(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeSubscribe(String requestId, List<String> cacheIds, List<String> keys,
                                            List<SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer b);

    protected abstract int encodeUnsubscribe(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeGetAllStats(String requestId, MutableDirectBuffer b);

    protected abstract int encodeGetAllTimers(String requestId, MutableDirectBuffer b);

    protected abstract int encodeBulk(String requestId, BulkOpsRequest request, MutableDirectBuffer b);

    @Test
    @DisplayName("create cache request round-trips cache id and request id")
    void createRoundTrips() {
        // Arrange + Act
        int length = encodeCreate(REQUEST_ID, CACHE_ID, buffer);
        var details = new CreateCacheRequestDetails<>(new ReusableString());
        decoder.decodeGetCreateCacheRequestDetails(buffer, 0, details);

        // Assert
        assertTrue(length > 0);
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("add cache entry request round-trips every field including ttl")
    void addRoundTrips() {
        // Arrange + Act
        encodeAdd(REQUEST_ID, CACHE_ID, KEY, VALUE, 42L, buffer);
        var details = new AddCacheEntryRequestDetails<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeAddCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(VALUE, details.getValue().value());
        assertEquals(42L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("add cache entry request wraps the request id onto the view while still decoding every other field in order")
    void addWrapsRequestIdViewAndPreservesFieldOrder() {
        // Arrange
        encodeAdd(REQUEST_ID, CACHE_ID, KEY, VALUE, 42L, buffer);
        var details = new AddCacheEntryRequestDetails<>(new ReusableString(), new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodeAddCacheEntryRequest(buffer, 0, details, requestIdView);

        // Assert - the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        // the details' String request id is intentionally left cleared on this allocation-free path
        assertEquals("", details.getRequestId());
        // every other var-data field still decodes correctly, proving the wrap preserves read order
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(VALUE, details.getValue().value());
        assertEquals(42L, details.getTtl());
    }

    @Test
    @DisplayName("get cache entry request round-trips cache id and key")
    void getRoundTrips() {
        // Arrange + Act
        encodeGet(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new GetCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeGetCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get cache entry request wraps the request id onto the view while still decoding every other field in order")
    void getWrapsRequestIdViewAndPreservesFieldOrder() {
        // Arrange
        encodeGet(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new GetCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodeGetCacheEntryRequest(buffer, 0, details, requestIdView);

        // Assert - the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        // the details' String request id is intentionally left cleared on this allocation-free path
        assertEquals("", details.getRequestId());
        // every other var-data field still decodes correctly, proving the wrap preserves read order
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
    }

    @Test
    @DisplayName("clear cache request round-trips cache id and request id")
    void clearRoundTrips() {
        // Arrange + Act
        encodeClear(REQUEST_ID, CACHE_ID, buffer);
        var details = new ClearCacheRequestDetails<>(new ReusableString());
        decoder.decodeClearCacheRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("delete cache request round-trips cache id and request id")
    void deleteRoundTrips() {
        // Arrange + Act
        encodeDelete(REQUEST_ID, CACHE_ID, buffer);
        var details = new DeleteCacheRequestDetails<>(new ReusableString());
        decoder.decodeGetDeleteCacheRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("remove cache entry request round-trips cache id, key and request id")
    void removeRoundTrips() {
        // Arrange + Act
        encodeRemove(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("cancel item removal request round-trips cache id, key and request id")
    void cancelRoundTrips() {
        // Arrange + Act
        encodeCancel(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeCancelItemRemovalRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("remove request wraps the request id onto the view while still decoding every other field in order")
    void removeWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeRemove(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
    }

    @Test
    @DisplayName("cancel removal request wraps the request id onto the view while still decoding every other field in order")
    void cancelWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeCancel(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeCancelItemRemovalRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
    }

    @Test
    @DisplayName("create cache request wraps the request id onto the view while still decoding the cache id")
    void createWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeCreate(REQUEST_ID, CACHE_ID, buffer);
        var details = new CreateCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCreateCacheRequestDetails(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("clear cache request wraps the request id onto the view while still decoding the cache id")
    void clearWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeClear(REQUEST_ID, CACHE_ID, buffer);
        var details = new ClearCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeClearCacheRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("delete cache request wraps the request id onto the view while still decoding the cache id")
    void deleteWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeDelete(REQUEST_ID, CACHE_ID, buffer);
        var details = new DeleteCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetDeleteCacheRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("get cache hash request wraps the request id onto the view while still decoding the cache id")
    void getCacheHashWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeGetCacheHash(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheHashRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("unsubscribe request wraps the request id onto the view while still decoding the cache id")
    void unsubscribeWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeUnsubscribe(REQUEST_ID, CACHE_ID, buffer);
        var details = new CacheUnsubscribeRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheUnsubscribeRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("get all stats request wraps the request id onto the view")
    void getAllStatsWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeGetAllStats(REQUEST_ID, buffer);
        var details = new GetCacheStatsRequestDetails();
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheStatsRequest(buffer, 0, details, requestIdView);

        assertRequestIdWrappedOntoView(requestIdView);
        assertEquals("", details.getRequestId());
    }

    private static void assertRequestIdWrappedOntoView(UnsafeBuffer requestIdView) {
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
    }

    @Test
    @DisplayName("patch value request round-trips cache id, key, value and request id")
    void patchRoundTrips() {
        // Arrange + Act
        encodePatch(REQUEST_ID, CACHE_ID, KEY, VALUE, buffer);
        var details = new PatchValueRequestDetails<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodePatchValueRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(VALUE, details.getValue().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("patch request wraps the request id onto the view while still decoding every other field in order")
    void patchWrapsRequestIdViewAndPreservesFieldOrder() {
        // Arrange
        encodePatch(REQUEST_ID, CACHE_ID, KEY, VALUE, buffer);
        var details = new PatchValueRequestDetails<>(new ReusableString(), new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        // Act
        decoder.decodePatchValueRequest(buffer, 0, details, requestIdView);

        // Assert - the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
        // the details' String request id is intentionally left cleared on this allocation-free path
        assertEquals("", details.getRequestId());
        // every other var-data field still decodes correctly, proving the wrap preserves read order
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(VALUE, details.getValue().value());
    }

    @Test
    @DisplayName("get all cache entries request round-trips cache id and request id")
    void getEntriesRoundTrips() {
        // Arrange + Act
        encodeGetEntries(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        decoder.decodeGetAllCacheEntriesRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get cache hash request round-trips cache id and request id")
    void getCacheHashRoundTrips() {
        // Arrange + Act
        encodeGetCacheHash(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        decoder.decodeGetCacheHashRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("subscribe request round-trips each item's cache id, key and mode")
    void subscribeRoundTrips() {
        // Arrange: one keyed PATCH subscription and one whole-cache (null key) FULL subscription.
        var cacheIds = List.of("cache-a", "cache-b");
        var keys = java.util.Arrays.asList("key-a", null);
        var modes = List.of(SubscriptionMode.PATCH, SubscriptionMode.FULL);

        // Act
        encodeSubscribe(REQUEST_ID, cacheIds, keys, modes, true, buffer);
        var details = new CacheSubscriptionRequestDetails<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        decoder.decodeCacheSubscriptionRequest(buffer, 0, details);

        // Assert
        assertTrue(details.isSendSnapshot());
        assertEquals(REQUEST_ID, details.getRequestId());
        assertEquals(2, details.getCacheId().size());
        assertEquals("cache-a", details.getCacheId().get(0).value());
        assertEquals("cache-b", details.getCacheId().get(1).value());
        assertEquals("key-a", details.getSubscriptionKey().get(0).value());
        assertNull(details.getSubscriptionKey().get(1));
        assertEquals(SubscriptionMode.PATCH, details.getSubscriptionMode().get(0));
        assertEquals(SubscriptionMode.FULL, details.getSubscriptionMode().get(1));
    }

    @Test
    @DisplayName("subscribe request with sendSnapshot=false round-trips the flag")
    void subscribeWithoutSnapshotRoundTrips() {
        // Arrange + Act
        encodeSubscribe(REQUEST_ID, List.of(CACHE_ID), java.util.Arrays.asList((String) null),
                List.of(SubscriptionMode.FULL), false, buffer);
        var details = new CacheSubscriptionRequestDetails<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        decoder.decodeCacheSubscriptionRequest(buffer, 0, details);

        // Assert
        assertFalse(details.isSendSnapshot());
        assertEquals(1, details.getCacheId().size());
    }

    @Test
    @DisplayName("unsubscribe request round-trips cache id and request id")
    void unsubscribeRoundTrips() {
        // Arrange + Act
        encodeUnsubscribe(REQUEST_ID, CACHE_ID, buffer);
        var details = new CacheUnsubscribeRequestDetails<>(new ReusableString());
        decoder.decodeGetCacheUnsubscribeRequest(buffer, 0, details);

        // Assert
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get all cache stats request round-trips the request id")
    void statsRoundTrips() {
        // Arrange + Act
        encodeGetAllStats(REQUEST_ID, buffer);
        var details = new GetCacheStatsRequestDetails();
        decoder.decodeGetCacheStatsRequest(buffer, 0, details);

        // Assert
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get all timers request round-trips the request id")
    void timersRoundTrips() {
        // Arrange + Act
        encodeGetAllTimers(REQUEST_ID, buffer);
        var details = new GetAllTimersRequestDetails();
        decoder.decodeGetAllTimersRequest(buffer, 0, details);

        // Assert
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("bulk operations request round-trips every operation in order")
    void bulkRoundTrips() {
        // Arrange: two operations of distinct types.
        var op1 = new CacheOperationRequest(BulkOperationType.ADD_ITEM, 10L, 0L, "op-1", CACHE_ID, KEY, VALUE);
        var op2 = new CacheOperationRequest(BulkOperationType.REMOVE_ITEM, 0L, 0L, "op-2", "cache-2", "key-2", "value-2");
        BulkOpsRequest request = new BulkCacheOpsRequest(REQUEST_ID, List.of(op1, op2));

        // Act
        encodeBulk(REQUEST_ID, request, buffer);
        var details = new BulkCacheOpsRequestDetails<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        decoder.decodeBulkCacheOperationsRequest(buffer, 0, details);

        // Assert
        assertEquals(REQUEST_ID, details.getRequestId());
        var operations = details.getOperations();
        assertEquals(2, operations.size());

        assertEquals("op-1", operations.get(0).getRequestId());
        assertEquals(CACHE_ID, operations.get(0).getCacheId().value());
        assertEquals(KEY, operations.get(0).getKey().value());
        assertEquals(VALUE, operations.get(0).getValue().value());
        assertEquals(10L, operations.get(0).getTtl());

        assertEquals("op-2", operations.get(1).getRequestId());
        assertEquals("cache-2", operations.get(1).getCacheId().value());
        assertEquals("key-2", operations.get(1).getKey().value());
        assertEquals("value-2", operations.get(1).getValue().value());
    }
}
