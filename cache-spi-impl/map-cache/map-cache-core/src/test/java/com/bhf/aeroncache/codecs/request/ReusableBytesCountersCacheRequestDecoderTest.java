package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.requests.*;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Decodes requests written by the String client encoder into {@link ReusableBytes}, checking every field. */
class ReusableBytesCountersCacheRequestDecoderTest {

    private static final String REQUEST_ID = "req-1";
    private static final ReusableString CACHE_ID = ReusableString.build("counters-é");
    private static final ReusableString COUNTER_ID = ReusableString.build("hits-★");

    private final ReusableStringCountersCacheRequestEncoder encoder = new ReusableStringCountersCacheRequestEncoder();
    private final ReusableBytesCountersCacheRequestDecoder decoder = new ReusableBytesCountersCacheRequestDecoder();
    private final MutableDirectBuffer buffer = new ExpandableArrayBuffer();
    private final UnsafeBuffer requestIdView = new UnsafeBuffer(new byte[0]);

    @Test
    @DisplayName("add round-trips every field in both forms")
    void addRoundTrips() {
        var value = new ReusableLong();
        value.copyFrom(7L);
        encoder.encodeAddCacheEntry(REQUEST_ID, CACHE_ID, COUNTER_ID, value, 42L, buffer);
        var details = new AddCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes(), new ReusableLong());

        decoder.decodeAddCacheEntryRequest(buffer, 0, details);
        assertIds(details.getCacheId(), details.getKey());
        assertEquals(REQUEST_ID, details.getRequestId());

        details.clear();
        decoder.decodeAddCacheEntryRequest(buffer, 0, details, requestIdView);
        assertIds(details.getCacheId(), details.getKey());
        assertRequestIdView();
        assertEquals(7L, details.getValue().value());
        assertEquals(42L, details.getTtl());
    }

    @Test
    @DisplayName("remove round-trips every field in both forms")
    void removeRoundTrips() {
        encoder.encodeRemoveCacheEntry(REQUEST_ID, CACHE_ID, COUNTER_ID, buffer);
        var details = new RemoveCacheEntryRequestDetails<>(new ReusableBytes(), new ReusableBytes());

        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details);
        assertIds(details.getCacheId(), details.getKey());
        assertEquals(REQUEST_ID, details.getRequestId());

        details.clear();
        decoder.decodeRemoveCacheEntryRequest(buffer, 0, details, requestIdView);
        assertIds(details.getCacheId(), details.getKey());
        assertRequestIdView();
    }

    @Test
    @DisplayName("cancel round-trips every field in both forms")
    void cancelRoundTrips() {
        encoder.encodeCancelItemRemoval(REQUEST_ID, CACHE_ID, COUNTER_ID, buffer);
        var details = new CancelItemRemovalRequestDetails<>(new ReusableBytes(), new ReusableBytes());

        decoder.decodeCancelItemRemovalRequest(buffer, 0, details);
        assertIds(details.getCacheId(), details.getKey());
        assertEquals(REQUEST_ID, details.getRequestId());

        details.clear();
        decoder.decodeCancelItemRemovalRequest(buffer, 0, details, requestIdView);
        assertIds(details.getCacheId(), details.getKey());
        assertRequestIdView();
    }

    @Test
    @DisplayName("increment, decrement and set wrap the request id and keep cache id and counter id")
    void counterChangesRoundTrip() {
        var increment = new IncrementCounterRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        encoder.encodeIncrementCounterRequest(REQUEST_ID, CACHE_ID, COUNTER_ID, 5L, 0, buffer);
        decoder.decodeIncrementCounterRequest(buffer, 0, increment, requestIdView);
        assertIds(increment.getCacheId(), increment.getCounterId());
        assertRequestIdView();

        var decrement = new DecrementCounterRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        encoder.encodeDecrementCounterRequest(REQUEST_ID, CACHE_ID, COUNTER_ID, 5L, 0, buffer);
        decoder.decodeDecrementCounterRequest(buffer, 0, decrement, requestIdView);
        assertIds(decrement.getCacheId(), decrement.getCounterId());
        assertRequestIdView();

        var set = new SetCounterRequestDetails<>(new ReusableBytes(), new ReusableBytes());
        encoder.encodeSetCounterRequest(REQUEST_ID, CACHE_ID, COUNTER_ID, 5L, 0, buffer);
        decoder.decodeSetCounterRequest(buffer, 0, set, requestIdView);
        assertIds(set.getCacheId(), set.getCounterId());
        assertRequestIdView();
    }

    @Test
    @DisplayName("subscribe round-trips each cache id and key, with no key for a whole-cache subscription")
    void subscribeRoundTrips() {
        encoder.encodeCacheSubscribe(REQUEST_ID, List.of(CACHE_ID, CACHE_ID), Arrays.asList(COUNTER_ID, null),
                List.of(SubscriptionMode.FULL, SubscriptionMode.FULL), true, buffer);
        var details = new CacheSubscriptionRequestDetails<>(SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);

        decoder.decodeCacheSubscriptionRequest(buffer, 0, details);

        assertEquals(REQUEST_ID, details.getRequestId());
        assertIds(details.getCacheId().get(0), details.getSubscriptionKey().get(0));
        assertEquals(CACHE_ID.value(), details.getCacheId().get(1).asString());
        assertNull(details.getSubscriptionKey().get(1));
    }

    @Test
    @DisplayName("get entries and get timers round-trip the request id")
    void batchedReadsRoundTrip() {
        var entries = new GetAllCacheEntriesRequestDetails<>(new ReusableBytes());
        encoder.encodeGetCacheEntries(REQUEST_ID, CACHE_ID, buffer);
        decoder.decodeGetAllCacheEntriesRequest(buffer, 0, entries);
        assertEquals(CACHE_ID.value(), entries.getCacheId().asString());
        assertEquals(REQUEST_ID, entries.getRequestId());

        var timers = new GetAllTimersRequestDetails();
        encoder.encodeGetAllTimers(REQUEST_ID, buffer);
        decoder.decodeGetAllTimersRequest(buffer, 0, timers);
        assertEquals(REQUEST_ID, timers.getRequestId());
    }

    private static void assertIds(ReusableBytes cacheId, ReusableBytes counterId) {
        assertEquals(CACHE_ID.value(), cacheId.asString());
        assertEquals(COUNTER_ID.value(), counterId.asString());
    }

    private void assertRequestIdView() {
        assertEquals(REQUEST_ID, requestIdView.getStringWithoutLengthUtf8(0, requestIdView.capacity()));
    }
}
