package com.bhf.aeroncache.ws.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.ws.bidi.BidiMessageCodec;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommandResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiEntries;
import com.bhf.aeroncache.ws.bidi.messages.BidiError;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribeAck;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the streaming websocket encoder to the Jackson databinding it replaces: for each hot frame the bytes
 * written must be identical to {@code ObjectMapper.writeValueAsBytes}, so the wire contract (field names,
 * field order, null fields and the enum-as-name discriminators) is unchanged. The bidi frames are also pinned
 * against the shared {@link BidiMessageCodec}, the serializer the gateway used before. A frame the encoder
 * does not special-case must take the databinding fallback.
 */
class WsJsonEncoderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final WsJsonEncoder ENCODER = new WsJsonEncoder(new ObjectMapper());
    private static final BidiMessageCodec CODEC = new BidiMessageCodec();

    private void assertMatchesJackson(Object frame) throws Exception {
        var streamed = ENCODER.encode(frame);
        var databound = MAPPER.writeValueAsBytes(frame);
        assertArrayEquals(databound, streamed,
                "expected " + new String(databound, StandardCharsets.UTF_8)
                        + " but was " + new String(streamed, StandardCharsets.UTF_8));
    }

    private void assertMatchesCodec(BidiServerMessage frame) throws Exception {
        var streamed = ENCODER.encode(frame);
        var codecBytes = CODEC.write(frame).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(codecBytes, streamed,
                "expected " + new String(codecBytes, StandardCharsets.UTF_8)
                        + " but was " + new String(streamed, StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- one-directional stream frames

    @Test
    void cacheUpdateEventWithStringValueMatchesJackson() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "v", "sub1"));
    }

    @Test
    void cacheUpdateEventWithOpaqueJsonStringValueMatchesJackson() throws Exception {
        // The value is a JSON document carried as a string and must be re-escaped identically.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.PATCH_ITEM, "k",
                "{\"a\":1,\"b\":\"x\"}", "sub1"));
    }

    @Test
    void cacheUpdateEventWithNullValueMatchesJackson() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", null, "sub1"));
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, "sub1"));
    }

    @Test
    void cacheUpdateEventWithNumericCounterValueMatchesJackson() throws Exception {
        // Counter values ride as JSON numbers, not strings.
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 42L, "sub1"));
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 7, "sub1"));
    }

    @Test
    void largeCacheUpdateValueMatchesJacksonAndGrowsTheBuffer() throws Exception {
        assertMatchesJackson(new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k",
                "x".repeat(8192), "sub1"));
    }

    @Test
    void subscriptionAckFallsBackToDatabinding() throws Exception {
        // The ack carries a list, so it takes the databinding fallback - byte-identical to Jackson.
        assertMatchesJackson(SubscriptionAck.of(List.of("7", "8"), "sub1"));
    }

    // ---------------------------------------------------------------- bidi stream frames

    @Test
    void bidiStreamUpdateMatchesJacksonAndCodec() throws Exception {
        var stringValued = new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "v", "corr1");
        assertMatchesJackson(BidiStreamUpdate.from(stringValued));
        assertMatchesCodec(BidiStreamUpdate.from(stringValued));

        var numericValued = new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.PATCH_ITEM, "k", 42L, "corr1");
        assertMatchesJackson(BidiStreamUpdate.from(numericValued));
        assertMatchesCodec(BidiStreamUpdate.from(numericValued));

        var nullValued = new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", null, "corr1");
        assertMatchesJackson(BidiStreamUpdate.from(nullValued));
        assertMatchesCodec(BidiStreamUpdate.from(nullValued));
    }

    @Test
    void bidiCommandResponseMatchesJacksonAndCodec() throws Exception {
        assertMatchesJackson(BidiCommandResponse.of("corr1", CacheOperationStatus.SUCCESS, "7", "k", "v"));
        assertMatchesCodec(BidiCommandResponse.of("corr1", CacheOperationStatus.SUCCESS, "7", "k", "v"));
        // A miss carries null key/value fields, which databinding emits as "key":null,"value":null.
        assertMatchesJackson(BidiCommandResponse.of("corr1", CacheOperationStatus.UNKNOWN_KEY, "7", null, null));
        assertMatchesCodec(BidiCommandResponse.of("corr1", CacheOperationStatus.UNKNOWN_KEY, "7", null, null));
    }

    @Test
    void bidiErrorMatchesJacksonAndCodec() throws Exception {
        assertMatchesJackson(BidiError.of("corr1", CacheOperationStatus.ERROR, "boom"));
        assertMatchesCodec(BidiError.of("corr1", CacheOperationStatus.ERROR, "boom"));
        assertMatchesJackson(BidiError.of(null, CacheOperationStatus.ERROR, "no correlation id"));
        assertMatchesCodec(BidiError.of(null, CacheOperationStatus.ERROR, "no correlation id"));
    }

    @Test
    void statusEnumIsWrittenAsItsName() throws Exception {
        var json = new String(ENCODER.encode(
                BidiCommandResponse.of("corr1", CacheOperationStatus.UNKNOWN_CACHE, "7", "k", "v")),
                StandardCharsets.UTF_8);
        assertEquals("{\"type\":\"commandResponse\",\"correlationId\":\"corr1\","
                + "\"status\":\"UNKNOWN_CACHE\",\"cacheId\":\"7\",\"key\":\"k\",\"value\":\"v\"}", json);
    }

    @Test
    void eventTypeEnumIsWrittenAsItsName() throws Exception {
        var json = new String(ENCODER.encode(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.DELETE_CACHE, null, null, "sub1")),
                StandardCharsets.UTF_8);
        assertEquals("{\"cacheId\":\"7\",\"eventType\":\"DELETE_CACHE\",\"itemKey\":null,"
                + "\"itemValue\":null,\"requestId\":\"sub1\"}", json);
    }

    // ---------------------------------------------------------------- batched frames fall back

    @Test
    void bidiEntriesFallsBackToDatabinding() throws Exception {
        var entries = BidiEntries.of("corr1", CacheOperationStatus.SUCCESS, "7",
                Map.of("k1", "v1"), true);
        assertMatchesJackson(entries);
        assertMatchesCodec(entries);
    }

    @Test
    void bidiSubscribeAckFallsBackToDatabinding() throws Exception {
        var ack = BidiSubscribeAck.of("corr1", List.of("7", "8"));
        assertMatchesJackson(ack);
        assertMatchesCodec(ack);
    }
}
