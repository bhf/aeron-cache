package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.NoOpIdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * The zero-copy DirectBuffer-view forward methods on {@link ClusterMessagePublisher} must put the exact same bytes
 * on the wire as the String methods for the same op. Driving a real {@link RegularStringCacheRequestEncoder} through
 * the publisher (not a mock) also proves the view overload is the one selected - a String overload would throw when
 * handed a buffer - so this guards both the encode and the overload resolution on the gateway's forward path.
 */
@DisplayName("ClusterMessagePublisher zero-copy forward")
class ClusterMessagePublisherZeroCopyForwardTest {

    private static final String REQUEST_ID = "req-999";
    private static final String CACHE_ID = "orders";
    private static final String KEY = "order-7";
    private static final String VALUE = "{\"qty\":3}";
    private static final long TTL = 1234L;

    /** Captures the most recent frame offered to the cluster, so two encodes can be compared byte-for-byte. */
    private static final class CapturingCache implements AeronCache {
        byte[] lastFrame = new byte[0];

        @Override
        public long offer(MutableDirectBuffer msgBuffer, int offset, int length) {
            lastFrame = new byte[length];
            msgBuffer.getBytes(offset, lastFrame);
            return 1;
        }

        @Override
        public int pollEgress() {
            return 0;
        }

        @Override
        public void sendKeepAlive() {
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }

    private final CapturingCache cache = new CapturingCache();
    private final ClusterMessagePublisher<String, String, String> publisher =
            new ClusterMessagePublisher<>(cache, NoOpIdleStrategy.INSTANCE, new RegularStringCacheRequestEncoder());

    private static UnsafeBuffer view(String s) {
        return new UnsafeBuffer(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("createCache forwards identical bytes")
    void createCache() {
        publisher.sendCreateCache(REQUEST_ID, CACHE_ID);
        byte[] fromString = cache.lastFrame;
        publisher.sendCreateCache(REQUEST_ID, view(CACHE_ID));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("addCacheEntry forwards identical bytes")
    void addCacheEntry() {
        publisher.addCacheEntry(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL);
        byte[] fromString = cache.lastFrame;
        publisher.addCacheEntry(REQUEST_ID, view(CACHE_ID), view(KEY), view(VALUE), TTL);
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("patchValue forwards identical bytes")
    void patchValue() {
        publisher.patchValue(REQUEST_ID, CACHE_ID, KEY, VALUE);
        byte[] fromString = cache.lastFrame;
        publisher.patchValue(REQUEST_ID, view(CACHE_ID), view(KEY), view(VALUE));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("removeCacheEntry forwards identical bytes")
    void removeCacheEntry() {
        publisher.removeCacheEntry(REQUEST_ID, CACHE_ID, KEY);
        byte[] fromString = cache.lastFrame;
        publisher.removeCacheEntry(REQUEST_ID, view(CACHE_ID), view(KEY));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("cancelItemRemoval forwards identical bytes")
    void cancelItemRemoval() {
        publisher.cancelItemRemoval(REQUEST_ID, CACHE_ID, KEY);
        byte[] fromString = cache.lastFrame;
        publisher.cancelItemRemoval(REQUEST_ID, view(CACHE_ID), view(KEY));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("clearCache forwards identical bytes")
    void clearCache() {
        publisher.clearCache(REQUEST_ID, CACHE_ID);
        byte[] fromString = cache.lastFrame;
        publisher.clearCache(REQUEST_ID, view(CACHE_ID));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("deleteCache forwards identical bytes")
    void deleteCache() {
        publisher.deleteCache(REQUEST_ID, CACHE_ID);
        byte[] fromString = cache.lastFrame;
        publisher.deleteCache(REQUEST_ID, view(CACHE_ID));
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("a view over a slice with non-zero offset is bounded by capacity")
    void boundedView() {
        // A length-bounded view over the middle of a larger buffer must forward only its own bytes.
        byte[] backing = "XXorders".getBytes(StandardCharsets.UTF_8);
        UnsafeBuffer bounded = new UnsafeBuffer(backing, 2, backing.length - 2);
        publisher.clearCache(REQUEST_ID, CACHE_ID);
        byte[] fromString = cache.lastFrame;
        publisher.clearCache(REQUEST_ID, bounded);
        assertArrayEquals(fromString, cache.lastFrame,
                "bounded view should encode the same as the equivalent String; got " + Arrays.toString(cache.lastFrame));
    }
}
