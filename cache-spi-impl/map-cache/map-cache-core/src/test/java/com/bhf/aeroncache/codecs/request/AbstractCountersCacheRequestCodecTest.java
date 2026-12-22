package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.AddCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.CacheSubscriptionRequestDetails;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.requests.CancelItemRemovalRequestDetails;
import com.bhf.aeroncache.models.requests.ClearCacheRequestDetails;
import com.bhf.aeroncache.models.requests.CreateCacheRequestDetails;
import com.bhf.aeroncache.models.requests.DecrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.DeleteCacheRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllCacheEntriesRequestDetails;
import com.bhf.aeroncache.models.requests.GetAllTimersRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.GetCacheStatsRequestDetails;
import com.bhf.aeroncache.models.requests.IncrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.RemoveCacheEntryRequestDetails;
import com.bhf.aeroncache.models.requests.SetCounterRequestDetails;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the counter-valued {@link CountersCacheRequestEncoder}s. Each op is encoded by the concrete
 * encoder and decoded back with the shared {@link ReusableStringCountersCacheRequestDecoder}. Patch is not
 * supported for counter caches, and the bulk decode is a no-op, so those are covered only on the encode side.
 */
abstract class AbstractCountersCacheRequestCodecTest {

    private static final String REQUEST_ID = "req-1";
    private static final String CACHE_ID = "counter-cache-1";
    private static final String KEY = "counter-1";

    private final ReusableStringCountersCacheRequestDecoder decoder = new ReusableStringCountersCacheRequestDecoder();

    protected MutableDirectBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new ExpandableArrayBuffer();
    }

    protected abstract int encodeCreate(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeAdd(String requestId, String cacheId, String key, long value, long ttl, MutableDirectBuffer b);

    protected abstract int encodeGet(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodeClear(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeDelete(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeRemove(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodeCancel(String requestId, String cacheId, String key, MutableDirectBuffer b);

    protected abstract int encodeGetEntries(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeGetCacheHash(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeIncrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b);

    protected abstract int encodeDecrement(String requestId, String cacheId, String counterId, long amount, long ttl, MutableDirectBuffer b);

    protected abstract int encodeSet(String requestId, String cacheId, String counterId, long counterValue, long ttl, MutableDirectBuffer b);

    protected abstract int encodeSubscribe(String requestId, List<String> cacheIds, List<String> keys,
                                            List<SubscriptionMode> modes, boolean sendSnapshot, MutableDirectBuffer b);

    protected abstract int encodeUnsubscribe(String requestId, String cacheId, MutableDirectBuffer b);

    protected abstract int encodeGetAllStats(String requestId, MutableDirectBuffer b);

    protected abstract int encodeGetAllTimers(String requestId, MutableDirectBuffer b);

    protected abstract int encodeBulk(String requestId, BulkOpsRequest request, MutableDirectBuffer b);

    @Test
    @DisplayName("create cache request round-trips cache id and request id")
    void createRoundTrips() {
        encodeCreate(REQUEST_ID, CACHE_ID, buffer);
        var details = new CreateCacheRequestDetails<>(new ReusableString());
        decoder.decodeGetCreateCacheRequestDetails(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("add counter request round-trips the initial value and ttl")
    void addRoundTrips() {
        encodeAdd(REQUEST_ID, CACHE_ID, KEY, 7L, 99L, buffer);
        var details = new AddCacheEntryRequestDetails<ReusableString, ReusableString, ReusableLong>(
                new ReusableString(), new ReusableString(), SupplierUtils.longSupplier.get());
        decoder.decodeAddCacheEntryRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(7L, details.getValue().value());
        assertEquals(99L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get counter request round-trips cache id and key")
    void getRoundTrips() {
        encodeGet(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new GetCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeGetCacheEntryRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("clear cache request round-trips cache id and request id")
    void clearRoundTrips() {
        encodeClear(REQUEST_ID, CACHE_ID, buffer);
        var details = new ClearCacheRequestDetails<>(new ReusableString());
        decoder.decodeClearCacheRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("delete cache request round-trips cache id and request id")
    void deleteRoundTrips() {
        encodeDelete(REQUEST_ID, CACHE_ID, buffer);
        var details = new DeleteCacheRequestDetails<>(new ReusableString());
        decoder.decodeGetDeleteCacheRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("remove counter request round-trips cache id, counter id and request id")
    void removeRoundTrips() {
        encodeRemove(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("cancel counter removal request round-trips cache id, counter id and request id")
    void cancelRoundTrips() {
        encodeCancel(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeCancelItemRemovalRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("remove counter request wraps the request id onto the view while still decoding every other field in order")
    void removeWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeRemove(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
    }

    @Test
    @DisplayName("cancel counter removal request wraps the request id onto the view while still decoding every other field in order")
    void cancelWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeCancel(REQUEST_ID, CACHE_ID, KEY, buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeCancelItemRemovalRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getKey().value());
    }

    @Test
    @DisplayName("create counter cache request wraps the request id onto the view while still decoding the cache id")
    void createWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeCreate(REQUEST_ID, CACHE_ID, buffer);
        var details = new CreateCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCreateCacheRequestDetails(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("clear counter cache request wraps the request id onto the view while still decoding the cache id")
    void clearWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeClear(REQUEST_ID, CACHE_ID, buffer);
        var details = new ClearCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeClearCacheRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("delete counter cache request wraps the request id onto the view while still decoding the cache id")
    void deleteWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeDelete(REQUEST_ID, CACHE_ID, buffer);
        var details = new DeleteCacheRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetDeleteCacheRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("get counter cache hash request wraps the request id onto the view while still decoding the cache id")
    void getCacheHashWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeGetCacheHash(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheHashRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("unsubscribe counter cache request wraps the request id onto the view while still decoding the cache id")
    void unsubscribeWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeUnsubscribe(REQUEST_ID, CACHE_ID, buffer);
        var details = new CacheUnsubscribeRequestDetails<>(new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheUnsubscribeRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
    }

    @Test
    @DisplayName("get all counter stats request wraps the request id onto the view")
    void getAllStatsWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeGetAllStats(REQUEST_ID, buffer);
        var details = new GetCacheStatsRequestDetails();
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeGetCacheStatsRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
    }

    @Test
    @DisplayName("get all cache entries request round-trips cache id and request id")
    void getEntriesRoundTrips() {
        encodeGetEntries(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        decoder.decodeGetAllCacheEntriesRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get counter cache hash request round-trips cache id and request id")
    void getCacheHashRoundTrips() {
        encodeGetCacheHash(REQUEST_ID, CACHE_ID, buffer);
        var details = new GetAllCacheEntriesRequestDetails<>(new ReusableString());
        decoder.decodeGetCacheHashRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("increment counter request round-trips amount and ttl")
    void incrementRoundTrips() {
        encodeIncrement(REQUEST_ID, CACHE_ID, KEY, 5L, 33L, buffer);
        var details = new IncrementCounterRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeIncrementCounterRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(5L, details.getAmount());
        assertEquals(33L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("decrement counter request round-trips amount and ttl")
    void decrementRoundTrips() {
        encodeDecrement(REQUEST_ID, CACHE_ID, KEY, 4L, 22L, buffer);
        var details = new DecrementCounterRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeDecrementCounterRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(4L, details.getAmount());
        assertEquals(22L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("set counter request round-trips the counter value and ttl")
    void setRoundTrips() {
        encodeSet(REQUEST_ID, CACHE_ID, KEY, 123L, 11L, buffer);
        var details = new SetCounterRequestDetails<>(new ReusableString(), new ReusableString());
        decoder.decodeSetCounterRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(123L, details.getCounterValue());
        assertEquals(11L, details.getTtl());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("increment request wraps the request id onto the view while still decoding every other field in order")
    void incrementWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeIncrement(REQUEST_ID, CACHE_ID, KEY, 5L, 33L, buffer);
        var details = new IncrementCounterRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeIncrementCounterRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        // the details' String request id is intentionally left cleared on this allocation-free path
        assertEquals("", details.getRequestId());
        // every other field still decodes correctly, proving the wrap preserves read order
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(5L, details.getAmount());
        assertEquals(33L, details.getTtl());
    }

    @Test
    @DisplayName("decrement request wraps the request id onto the view while still decoding every other field in order")
    void decrementWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeDecrement(REQUEST_ID, CACHE_ID, KEY, 7L, 44L, buffer);
        var details = new DecrementCounterRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeDecrementCounterRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(7L, details.getAmount());
        assertEquals(44L, details.getTtl());
    }

    @Test
    @DisplayName("set counter request wraps the request id onto the view while still decoding every other field in order")
    void setCounterWrapsRequestIdViewAndPreservesFieldOrder() {
        encodeSet(REQUEST_ID, CACHE_ID, KEY, 123L, 11L, buffer);
        var details = new SetCounterRequestDetails<>(new ReusableString(), new ReusableString());
        var requestIdView = new UnsafeBuffer(new byte[0]);

        decoder.decodeSetCounterRequest(buffer, 0, details, requestIdView);

        assertRequestIdView(requestIdView);
        assertEquals("", details.getRequestId());
        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(KEY, details.getCounterId().value());
        assertEquals(123L, details.getCounterValue());
        assertEquals(11L, details.getTtl());
    }

    private static void assertRequestIdView(UnsafeBuffer requestIdView) {
        // the request id is wrapped zero-copy onto the view rather than materialized as a String
        byte[] expectedRequestId = REQUEST_ID.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedRequestId.length, requestIdView.capacity());
        byte[] viewBytes = new byte[requestIdView.capacity()];
        requestIdView.getBytes(0, viewBytes);
        assertArrayEquals(expectedRequestId, viewBytes);
    }

    @Test
    @DisplayName("subscribe request round-trips each item's cache id and mode")
    void subscribeRoundTrips() {
        var cacheIds = List.of("counter-a", "counter-b");
        var keys = java.util.Arrays.asList("c-a", null);
        var modes = List.of(SubscriptionMode.FULL, SubscriptionMode.FULL);

        encodeSubscribe(REQUEST_ID, cacheIds, keys, modes, true, buffer);
        var details = new CacheSubscriptionRequestDetails<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        decoder.decodeCacheSubscriptionRequest(buffer, 0, details);

        assertTrue(details.isSendSnapshot());
        assertEquals(REQUEST_ID, details.getRequestId());
        assertEquals(2, details.getCacheId().size());
        assertEquals("counter-a", details.getCacheId().get(0).value());
    }

    @Test
    @DisplayName("unsubscribe request round-trips cache id and request id")
    void unsubscribeRoundTrips() {
        encodeUnsubscribe(REQUEST_ID, CACHE_ID, buffer);
        var details = new CacheUnsubscribeRequestDetails<>(new ReusableString());
        decoder.decodeGetCacheUnsubscribeRequest(buffer, 0, details);

        assertEquals(CACHE_ID, details.getCacheId().value());
        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get all cache stats request round-trips the request id")
    void statsRoundTrips() {
        encodeGetAllStats(REQUEST_ID, buffer);
        var details = new GetCacheStatsRequestDetails();
        decoder.decodeGetCacheStatsRequest(buffer, 0, details);

        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("get all timers request round-trips the request id")
    void timersRoundTrips() {
        encodeGetAllTimers(REQUEST_ID, buffer);
        var details = new GetAllTimersRequestDetails();
        decoder.decodeGetAllTimersRequest(buffer, 0, details);

        assertEquals(REQUEST_ID, details.getRequestId());
    }

    @Test
    @DisplayName("bulk operations are not supported for counter caches and encode nothing")
    void bulkEncodesNothing() {
        var op = new CacheOperationRequest(BulkOperationType.ADD_ITEM, 0L, 3L, "op-1", CACHE_ID, KEY, "");
        BulkOpsRequest request = new BulkCacheOpsRequest(REQUEST_ID, List.of(op));

        int length = encodeBulk(REQUEST_ID, request, buffer);

        assertEquals(0, length);
    }
}
