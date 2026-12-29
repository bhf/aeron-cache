package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.types.ReusableBytes;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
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
 * Pins the dsl-json streaming codec to the Jackson baseline: every frame the streaming websocket and SSE
 * gateways push - the hot {@link CacheUpdateEvent} and the {@link SubscriptionAck} - must encode to the same
 * bytes under both codecs, and to the same bytes {@code ObjectMapper.writeValueAsBytes} produces. This is the
 * guardrail for the allocation A/B: if the two codecs did not produce identical wire bytes, comparing their
 * allocation profiles would be meaningless.
 */
class DslJsonStreamCodecParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final StreamCodec jackson = new JacksonStreamCodec();
    private final StreamCodec dsl = new DslJsonStreamCodec();

    private void assertEventParity(CacheUpdateEvent<?> event) throws Exception {
        var databound = MAPPER.writeValueAsBytes(event);
        var viaJackson = jackson.encode(event);
        var viaDsl = dsl.encode(event);
        assertArrayEquals(databound, viaJackson, "jackson codec diverged from databinding for " + event);
        assertArrayEquals(databound, viaDsl,
                "expected " + new String(databound, StandardCharsets.UTF_8)
                        + " but was " + new String(viaDsl, StandardCharsets.UTF_8));

        // The StreamingUpdate fan-out flyweight must encode byte-for-byte as its CacheUpdateEvent does, under both
        // codecs: the gateways take this overload per subscriber, so any divergence would corrupt the stream.
        var update = StreamingUpdate.of(event.cacheId(), event.eventType(), event.itemKey(), event.itemValue(),
                event.requestId());
        assertArrayEquals(databound, jackson.encode(update), "jackson StreamingUpdate diverged from databinding");
        assertArrayEquals(databound, dsl.encode(update), "dsl StreamingUpdate diverged from databinding");

        // As must one decoded to bytes, whichever codec first reads its text
        var decoded = StreamingUpdate.of(bytes(event.cacheId()), event.eventType(), bytes(event.itemKey()),
                event.itemValue() instanceof String text ? bytes(text) : event.itemValue(), bytes(event.requestId()));
        assertArrayEquals(databound, dsl.encode(decoded), "dsl StreamingUpdate of bytes diverged from databinding");
        assertArrayEquals(databound, jackson.encode(decoded), "jackson StreamingUpdate of bytes diverged from databinding");
        assertArrayEquals(databound, dsl.encode(decoded), "dsl StreamingUpdate diverged once read as text");
    }

    private static ReusableBytes bytes(String text) {
        return text == null ? null : ReusableBytes.build(text);
    }

    private void assertAckParity(SubscriptionAck ack) throws Exception {
        var databound = MAPPER.writeValueAsBytes(ack);
        var viaJackson = jackson.encode(ack);
        var viaDsl = dsl.encode(ack);
        assertArrayEquals(databound, viaJackson, "jackson codec diverged from databinding for " + ack);
        assertArrayEquals(databound, viaDsl,
                "expected " + new String(databound, StandardCharsets.UTF_8)
                        + " but was " + new String(viaDsl, StandardCharsets.UTF_8));
    }

    @Test
    void stringValueEncodeParity() throws Exception {
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "v", "sub1"));
    }

    @Test
    void opaqueJsonStringValueEncodeParity() throws Exception {
        // The value is a JSON document carried as a string and must be re-escaped identically.
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.PATCH_ITEM, "k",
                "{\"a\":1,\"b\":\"x\"}", "sub1"));
    }

    @Test
    void numericValueEncodeParity() throws Exception {
        // Counter values ride as JSON numbers, not strings.
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 42L, "sub1"));
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 7, "sub1"));
    }

    @Test
    void nullValueEncodeParity() throws Exception {
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", null, "sub1"));
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, "sub1"));
    }

    @Test
    void multibyteValueEncodeParity() throws Exception {
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "naïve", "café ☕", "sub1"));
    }

    @Test
    void largeValueEncodeParity() throws Exception {
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                "x".repeat(8192), "sub1"));
    }

    @Test
    void nonStreamableValueFallsBackToDatabinding() throws Exception {
        // A value type the hand-written path does not reproduce (a map) must take the databinding fallback.
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                Map.of("nested", "value"), "sub1"));
    }

    @Test
    void reuseAfterLargeFrameStaysCorrect() throws Exception {
        // A frame past the reuse threshold evicts the grown writer; the next small frame must still encode
        // exactly, proving the writer is reset between calls with no bleed-over from the large one.
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                "x".repeat(70_000), "sub1"));
        assertEventParity(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", "v", "sub1"));
    }

    @Test
    void eventTypeEnumIsWrittenAsItsName() throws Exception {
        var json = new String(dsl.encode(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.DELETE_CACHE, null, null, "sub1")),
                StandardCharsets.UTF_8);
        assertEquals("{\"cacheId\":\"7\",\"eventType\":\"DELETE_CACHE\",\"itemKey\":null,"
                + "\"itemValue\":null,\"requestId\":\"sub1\"}", json);
    }

    @Test
    void subscriptionAckEncodeParity() throws Exception {
        assertAckParity(SubscriptionAck.of(List.of("7", "8"), "req1"));
        assertAckParity(SubscriptionAck.of(List.of(), "req1"));
        assertAckParity(SubscriptionAck.of(List.of("only"), "req2"));
    }

    @Test
    void concurrentEncodesAreThreadIsolated() throws Exception {
        // The codec is one shared instance called from many threads; the per-thread writer must keep concurrent
        // encodes from corrupting each other. Each thread encodes its own distinct frame many times and checks
        // every result still matches Jackson.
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
                            if (!Arrays.equals(expected, dsl.encode(event))) {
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
}
