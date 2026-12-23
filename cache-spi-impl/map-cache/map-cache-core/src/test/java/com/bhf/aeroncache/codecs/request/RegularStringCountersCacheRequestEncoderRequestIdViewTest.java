package com.bhf.aeroncache.codecs.request;

import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Parity between the fully zero-copy encode overloads of {@link RegularStringCountersCacheRequestEncoder} (requestId
 * carried as a {@link org.agrona.DirectBuffer} view, written with {@code putRequestId}) and its String overloads,
 * mirroring {@link RegularStringCacheRequestEncoderRequestIdViewTest} for counter caches. Counter reads
 * (getEntry/getEntries/getHash) only reach the cluster on the non-near read path.
 */
@DisplayName("RegularStringCountersCacheRequestEncoder requestId-view overloads")
class RegularStringCountersCacheRequestEncoderRequestIdViewTest {

    private static final String REQUEST_ID = "req-98765";
    private static final String CACHE_ID = "counters";
    private static final String KEY = "visits";
    private static final long AMOUNT = 3L;
    private static final long TTL = 5000L;

    private final RegularStringCountersCacheRequestEncoder encoder = new RegularStringCountersCacheRequestEncoder();
    private final MutableDirectBuffer stringBuffer = new ExpandableArrayBuffer();
    private final MutableDirectBuffer viewBuffer = new ExpandableArrayBuffer();

    private static UnsafeBuffer view(String s) {
        return new UnsafeBuffer(s.getBytes(StandardCharsets.UTF_8));
    }

    private void assertParity(int stringLength, int viewLength) {
        assertEquals(stringLength, viewLength, "encoded length differs between String and requestId-view encode");
        byte[] fromString = new byte[stringLength];
        byte[] fromView = new byte[viewLength];
        stringBuffer.getBytes(0, fromString);
        viewBuffer.getBytes(0, fromView);
        assertArrayEquals(fromString, fromView, "encoded wire bytes differ between String and requestId-view encode");
    }

    @Test
    @DisplayName("addCounterEntry")
    void addCounterEntry() {
        int a = encoder.encodeAddCacheEntry(REQUEST_ID, CACHE_ID, KEY, AMOUNT, TTL, stringBuffer);
        int b = encoder.encodeAddCounterEntry(view(REQUEST_ID), view(CACHE_ID), view(KEY), AMOUNT, TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("incrementCounter")
    void incrementCounter() {
        int a = encoder.encodeIncrementCounterRequest(REQUEST_ID, CACHE_ID, KEY, AMOUNT, TTL, stringBuffer);
        int b = encoder.encodeIncrementCounterRequest(view(REQUEST_ID), view(CACHE_ID), view(KEY), AMOUNT, TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("decrementCounter")
    void decrementCounter() {
        int a = encoder.encodeDecrementCounterRequest(REQUEST_ID, CACHE_ID, KEY, AMOUNT, TTL, stringBuffer);
        int b = encoder.encodeDecrementCounterRequest(view(REQUEST_ID), view(CACHE_ID), view(KEY), AMOUNT, TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("setCounter")
    void setCounter() {
        int a = encoder.encodeSetCounterRequest(REQUEST_ID, CACHE_ID, KEY, AMOUNT, TTL, stringBuffer);
        int b = encoder.encodeSetCounterRequest(view(REQUEST_ID), view(CACHE_ID), view(KEY), AMOUNT, TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("removeCacheEntry")
    void removeCacheEntry() {
        int a = encoder.encodeRemoveCacheEntry(REQUEST_ID, CACHE_ID, KEY, stringBuffer);
        int b = encoder.encodeRemoveCacheEntry(view(REQUEST_ID), view(CACHE_ID), view(KEY), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("getCacheEntry")
    void getCacheEntry() {
        int a = encoder.encodeGetCacheEntry(REQUEST_ID, CACHE_ID, KEY, stringBuffer);
        int b = encoder.encodeGetCacheEntry(view(REQUEST_ID), view(CACHE_ID), view(KEY), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("getCacheEntries")
    void getCacheEntries() {
        int a = encoder.encodeGetCacheEntries(REQUEST_ID, CACHE_ID, stringBuffer);
        int b = encoder.encodeGetCacheEntries(view(REQUEST_ID), view(CACHE_ID), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("getCacheHash")
    void getCacheHash() {
        int a = encoder.encodeGetCacheHash(REQUEST_ID, CACHE_ID, stringBuffer);
        int b = encoder.encodeGetCacheHash(view(REQUEST_ID), view(CACHE_ID), viewBuffer);
        assertParity(a, b);
    }
}
