package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the shared {@link CacheUpdateEventEncoder} - used by both the websocket and SSE gateways for the hot
 * streamed-update frame - to the Jackson databinding it replaces: the bytes written must be identical to
 * {@code ObjectMapper.writeValueAsBytes}, so the wire contract (field names, field order, null fields and the
 * enum-as-name {@code eventType}) is unchanged. A non-streamable {@code itemValue} must take the databinding
 * fallback, also byte-identical.
 */
class CacheUpdateEventEncoderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final CacheUpdateEventEncoder ENCODER = new CacheUpdateEventEncoder(new ObjectMapper());

    private void assertMatchesJackson(CacheUpdateEvent<?> event) throws Exception {
        // Arrange / Act
        var streamed = ENCODER.encode(event);
        var databound = MAPPER.writeValueAsBytes(event);

        // Assert
        assertArrayEquals(databound, streamed,
                "expected " + new String(databound, StandardCharsets.UTF_8)
                        + " but was " + new String(streamed, StandardCharsets.UTF_8));
    }

    @Test
    void stringValueMatchesJackson() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "v", "sub1"));
    }

    @Test
    void opaqueJsonStringValueMatchesJackson() throws Exception {
        // The value is a JSON document carried as a string and must be re-escaped identically.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.PATCH_ITEM, "k",
                "{\"a\":1,\"b\":\"x\"}", "sub1"));
    }

    @Test
    void nullValueMatchesJackson() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", null, "sub1"));
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, "sub1"));
    }

    @Test
    void numericValueMatchesJackson() throws Exception {
        // Counter values ride as JSON numbers, not strings.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 42L, "sub1"));
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 7, "sub1"));
    }

    @Test
    void largeValueMatchesJacksonAndGrowsTheBuffer() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                "x".repeat(8192), "sub1"));
    }

    @Test
    void nonStreamableValueFallsBackToDatabinding() throws Exception {
        // A value type the streaming path does not reproduce (a map) must take the databinding fallback.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                Map.of("nested", "value"), "sub1"));
    }

    @Test
    void reuseAfterLargeFrameStaysCorrect() throws Exception {
        // A frame past the reuse threshold evicts the grown builder; the next small frame must still encode
        // exactly, proving the builder is reset between calls with no bleed-over from the large one.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                "x".repeat(70_000), "sub1"));
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", "v", "sub1"));
    }

    @Test
    void concurrentEncodesAreThreadIsolated() throws Exception {
        // The encoder is one shared instance called from many threads; the per-thread builder must keep
        // concurrent encodes from corrupting each other. Each thread encodes its own distinct event many times
        // and checks every result still matches Jackson.
        final int threads = 8;
        final int iterations = 500;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        var errors = new CopyOnWriteArrayList<Throwable>();
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(threads);
        try {
            for (int t = 0; t < threads; t++) {
                final int id = t;
                pool.execute(() -> {
                    try {
                        var event = new CacheUpdateEvent<>("cache" + id, CacheUpdateEvent.EventType.ADD_ITEM,
                                "k" + id, "v" + id + "-" + "y".repeat(id * 100), "sub" + id);
                        var expected = MAPPER.writeValueAsBytes(event);
                        start.await();
                        for (int i = 0; i < iterations; i++) {
                            if (!Arrays.equals(expected, ENCODER.encode(event))) {
                                throw new AssertionError("mismatch on thread " + id);
                            }
                        }
                    } catch (Throwable e) {
                        errors.add(e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "threads did not finish in time");
        } finally {
            pool.shutdownNow();
        }
        assertTrue(errors.isEmpty(), "concurrent encode errors: " + errors);
    }

    @Test
    void eventTypeEnumIsWrittenAsItsName() throws Exception {
        // Arrange / Act
        var json = new String(ENCODER.encode(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.DELETE_CACHE, null, null, "sub1")),
                StandardCharsets.UTF_8);

        // Assert
        assertEquals("{\"cacheId\":\"7\",\"eventType\":\"DELETE_CACHE\",\"itemKey\":null,"
                + "\"itemValue\":null,\"requestId\":\"sub1\"}", json);
    }
}
