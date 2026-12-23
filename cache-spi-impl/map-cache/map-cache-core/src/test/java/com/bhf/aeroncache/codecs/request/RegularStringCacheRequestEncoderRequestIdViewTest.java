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
 * The fully zero-copy encode overloads of {@link RegularStringCacheRequestEncoder} - which take the requestId
 * (correlationId) as a {@link org.agrona.DirectBuffer} view too, written with {@code putRequestId} - must emit a
 * wire message byte-for-byte identical to the String overload of the same op. Proving parity against the trusted
 * String encoder fixes both the var-data field order (requestId's position differs per message) and the on-wire
 * bytes without re-testing the decoder.
 */
@DisplayName("RegularStringCacheRequestEncoder requestId-view overloads")
class RegularStringCacheRequestEncoderRequestIdViewTest {

    private static final String REQUEST_ID = "req-12345";
    private static final String CACHE_ID = "orders";
    private static final String KEY = "order-42";
    private static final String VALUE = "{\"qty\":7}";
    private static final long TTL = 5000L;

    private final RegularStringCacheRequestEncoder encoder = new RegularStringCacheRequestEncoder();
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
    @DisplayName("addCacheEntry")
    void addCacheEntry() {
        int a = encoder.encodeAddCacheEntry(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL, stringBuffer);
        int b = encoder.encodeAddCacheEntry(view(REQUEST_ID), view(CACHE_ID), view(KEY), view(VALUE), TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("patchValue")
    void patchValue() {
        int a = encoder.encodePatchValue(REQUEST_ID, CACHE_ID, KEY, VALUE, stringBuffer);
        int b = encoder.encodePatchValue(view(REQUEST_ID), view(CACHE_ID), view(KEY), view(VALUE), viewBuffer);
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
