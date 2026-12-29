package com.bhf.aeroncache.codecs.request;

import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("RegularStringCacheRequestEncoder zero-copy view overloads")
class RegularStringCacheRequestEncoderZeroCopyTest {

    private static final String REQUEST_ID = "req-12345";
    private static final String CACHE_ID = "orders";
    private static final String KEY = "order-42";
    private static final String VALUE = "{\"qty\":7}";
    private static final long TTL = 5000L;

    private final RegularStringCacheRequestEncoder encoder = new RegularStringCacheRequestEncoder();
    private final MutableDirectBuffer stringBuffer = new ExpandableArrayBuffer();
    private final MutableDirectBuffer viewBuffer = new ExpandableArrayBuffer();

    /** A length-bounded view (capacity == length) over the UTF-8 bytes of {@code s}, as a decoder's wrapXxx yields. */
    private static UnsafeBuffer view(String s) {
        return new UnsafeBuffer(s.getBytes(StandardCharsets.UTF_8));
    }

    private void assertParity(int stringLength, int viewLength) {
        assertEquals(stringLength, viewLength, "encoded length differs between String and view encode");
        byte[] fromString = new byte[stringLength];
        byte[] fromView = new byte[viewLength];
        stringBuffer.getBytes(0, fromString);
        viewBuffer.getBytes(0, fromView);
        assertArrayEquals(fromString, fromView, "encoded wire bytes differ between String and view encode");
    }

    @Test
    @DisplayName("createCache")
    void createCache() {
        int a = encoder.encodeCreateCacheRequest(REQUEST_ID, CACHE_ID, stringBuffer);
        int b = encoder.encodeCreateCacheRequest(REQUEST_ID, view(CACHE_ID), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("addCacheEntry")
    void addCacheEntry() {
        int a = encoder.encodeAddCacheEntry(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL, stringBuffer);
        int b = encoder.encodeAddCacheEntry(REQUEST_ID, view(CACHE_ID), view(KEY), view(VALUE), TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("patchValue")
    void patchValue() {
        int a = encoder.encodePatchValue(REQUEST_ID, CACHE_ID, KEY, VALUE, stringBuffer);
        int b = encoder.encodePatchValue(REQUEST_ID, view(CACHE_ID), view(KEY), view(VALUE), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("removeCacheEntry")
    void removeCacheEntry() {
        int a = encoder.encodeRemoveCacheEntry(REQUEST_ID, CACHE_ID, KEY, stringBuffer);
        int b = encoder.encodeRemoveCacheEntry(REQUEST_ID, view(CACHE_ID), view(KEY), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("cancelItemRemoval")
    void cancelItemRemoval() {
        int a = encoder.encodeCancelItemRemoval(REQUEST_ID, CACHE_ID, KEY, stringBuffer);
        int b = encoder.encodeCancelItemRemoval(REQUEST_ID, view(CACHE_ID), view(KEY), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("clearCache")
    void clearCache() {
        int a = encoder.encodeClearCache(REQUEST_ID, CACHE_ID, stringBuffer);
        int b = encoder.encodeClearCache(REQUEST_ID, view(CACHE_ID), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("deleteCache")
    void deleteCache() {
        int a = encoder.encodeDeleteCache(REQUEST_ID, CACHE_ID, stringBuffer);
        int b = encoder.encodeDeleteCache(REQUEST_ID, view(CACHE_ID), viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("empty value encodes identically")
    void emptyValueParity() {
        int a = encoder.encodeAddCacheEntry(REQUEST_ID, CACHE_ID, KEY, "", TTL, stringBuffer);
        int b = encoder.encodeAddCacheEntry(REQUEST_ID, view(CACHE_ID), view(KEY), view(""), TTL, viewBuffer);
        assertParity(a, b);
    }

    @Test
    @DisplayName("cache lifecycle, cancel and admin requests with the request id as bytes too")
    void requestIdViews() {
        assertParity(encoder.encodeCreateCacheRequest(REQUEST_ID, CACHE_ID, stringBuffer),
                encoder.encodeCreateCacheRequest(view(REQUEST_ID), view(CACHE_ID), viewBuffer));
        assertParity(encoder.encodeClearCache(REQUEST_ID, CACHE_ID, stringBuffer),
                encoder.encodeClearCache(view(REQUEST_ID), view(CACHE_ID), viewBuffer));
        assertParity(encoder.encodeDeleteCache(REQUEST_ID, CACHE_ID, stringBuffer),
                encoder.encodeDeleteCache(view(REQUEST_ID), view(CACHE_ID), viewBuffer));
        assertParity(encoder.encodeCancelItemRemoval(REQUEST_ID, CACHE_ID, KEY, stringBuffer),
                encoder.encodeCancelItemRemoval(view(REQUEST_ID), view(CACHE_ID), view(KEY), viewBuffer));
        assertParity(encoder.encodeGetAllCacheStats(REQUEST_ID, stringBuffer),
                encoder.encodeGetAllCacheStats(view(REQUEST_ID), viewBuffer));
        assertParity(encoder.encodeGetAllTimers(REQUEST_ID, stringBuffer),
                encoder.encodeGetAllTimers(view(REQUEST_ID), viewBuffer));
    }
}
