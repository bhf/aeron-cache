package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
