package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.NoOpIdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * Counter-cache counterpart of {@link ClusterMessagePublisherZeroCopyForwardTest}: the zero-copy forward methods for
 * counter writes must put the same bytes on the wire as their String/long equivalents, driven through a real
 * {@link RegularStringCountersCacheRequestEncoder}.
 */
@DisplayName("ClusterMessagePublisher counter zero-copy forward")
class ClusterMessagePublisherCountersZeroCopyForwardTest {

    private static final String REQUEST_ID = "req-77";
    private static final String CACHE_ID = "counters";
    private static final String KEY = "hits";
    private static final long VALUE = 9L;
    private static final long TTL = 321L;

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
    private final ClusterMessagePublisher<String, String, Long> publisher =
            new ClusterMessagePublisher<>(cache, NoOpIdleStrategy.INSTANCE, new RegularStringCountersCacheRequestEncoder());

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
    @DisplayName("addCounterEntry forwards same bytes as the String add")
    void addCounterEntry() {
        publisher.addCacheEntry(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL);
        byte[] fromString = cache.lastFrame;
        publisher.addCounterEntry(REQUEST_ID, view(CACHE_ID), view(KEY), VALUE, TTL);
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("incrementCounter forwards identical bytes")
    void incrementCounter() {
        publisher.incrementCounter(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL);
        byte[] fromString = cache.lastFrame;
        publisher.incrementCounter(REQUEST_ID, view(CACHE_ID), view(KEY), VALUE, TTL);
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("decrementCounter forwards identical bytes")
    void decrementCounter() {
        publisher.decrementCounter(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL);
        byte[] fromString = cache.lastFrame;
        publisher.decrementCounter(REQUEST_ID, view(CACHE_ID), view(KEY), VALUE, TTL);
        assertArrayEquals(fromString, cache.lastFrame);
    }

    @Test
    @DisplayName("setCounter forwards identical bytes")
    void setCounter() {
        publisher.setCounter(REQUEST_ID, CACHE_ID, KEY, VALUE, TTL);
        byte[] fromString = cache.lastFrame;
        publisher.setCounter(REQUEST_ID, view(CACHE_ID), view(KEY), VALUE, TTL);
        assertArrayEquals(fromString, cache.lastFrame);
    }
}
