package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.bulk.responses.CacheOperationResponse;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.TimerType;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulk;
import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulkResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommandResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiEntries;
import com.bhf.aeroncache.ws.bidi.messages.BidiError;
import com.bhf.aeroncache.ws.bidi.messages.BidiHash;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiStats;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribe;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribeAck;
import com.bhf.aeroncache.ws.bidi.messages.BidiTimers;
import com.bhf.aeroncache.ws.bidi.messages.BidiUnsubscribe;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins the dsl-json codec to the Jackson baseline: every outbound frame must encode to the same bytes, and
 * every inbound frame must decode to an equal record. This is the guardrail for the allocation A/B - if the two
 * codecs did not produce identical wire bytes, comparing their allocation profiles would be meaningless.
 */
class DslJsonBidiCodecParityTest {

    private final BidiCodec jackson = new JacksonBidiCodec();
    private final BidiCodec dsl = new DslJsonBidiCodec();

    private void assertEncodeParity(BidiServerMessage frame) {
        var expected = jackson.encode(frame);
        var actual = dsl.encode(frame);
        assertArrayEquals(expected, actual,
                "expected " + new String(expected, StandardCharsets.UTF_8)
                        + " but was " + new String(actual, StandardCharsets.UTF_8));
    }

    private void assertDecodeParity(String json) {
        assertEquals(jackson.parse(json), comparable(dsl.parse(json)),
                "decode mismatch for " + json);
        assertEquals(jackson.parse(json.getBytes(StandardCharsets.UTF_8)),
                comparable(dsl.parse(json.getBytes(StandardCharsets.UTF_8))), "byte decode mismatch for " + json);
    }

    /** Bulk operations may be views over their frame, which are only equal to themselves. */
    private static BidiClientMessage comparable(BidiClientMessage message) {
        if (!(message instanceof BidiBulk bulk) || bulk.operations() == null) {
            return message;
        }
        return new BidiBulk(bulk.correlationId(), bulk.operations().stream()
                .map(operation -> new CacheOperationRequest(operation.operationType(), operation.ttl(),
                        operation.counterValue(), operation.requestId(), operation.cacheId(), operation.key(),
                        operation.value()))
                .toList());
    }

    @Test
    void commandResponseEncodeParity() {
        assertEncodeParity(BidiCommandResponse.of("c1", CacheOperationStatus.SUCCESS, "7", "k", "v"));
        assertEncodeParity(BidiCommandResponse.of("c1", CacheOperationStatus.UNKNOWN_KEY, "7", null, null));
        assertEncodeParity(BidiCommandResponse.of(null, null, null, null, null));
        assertEncodeParity(BidiCommandResponse.of("c1", CacheOperationStatus.UNKNOWN_CACHE, "7", "k", "v"));
    }

    @Test
    void streamUpdateEncodeParity() {
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "v", "corr1")));
        // Opaque value that is itself a JSON document carried as a string - must be re-escaped identically.
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.PATCH_ITEM, "k", "{\"a\":1,\"b\":\"x\"}", "corr1")));
        // Counter value rides as a JSON number, not a string.
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 42L, "corr1")));
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", 7, "corr1")));
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.REMOVE_ITEM, "k", null, "corr1")));
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, "corr1")));
        assertEncodeParity(BidiStreamUpdate.from(
                new CacheUpdateEvent<>("7", CacheUpdateEvent.EventType.ADD_ITEM, "k", "x".repeat(8192), "corr1")));
    }

    @Test
    void errorEncodeParity() {
        assertEncodeParity(BidiError.of("c1", CacheOperationStatus.ERROR, "boom"));
        assertEncodeParity(BidiError.of(null, CacheOperationStatus.ERROR, "no correlation id"));
    }

    @Test
    void entriesEncodeParity() {
        assertEncodeParity(BidiEntries.of("c4", CacheOperationStatus.SUCCESS, "7", Map.of("k1", "v1"), true, 0xABCDL));
        assertEncodeParity(BidiEntries.of("c4", CacheOperationStatus.UNKNOWN_CACHE, "7", Map.of(), true, 0L));
    }

    @Test
    void statsEncodeParity() {
        assertEncodeParity(BidiStats.of("c5", CacheOperationStatus.SUCCESS,
                List.of(new BidiStats.StatEntry("7", 10, 3, 1, 7)), true));
    }

    @Test
    void hashEncodeParity() {
        assertEncodeParity(BidiHash.of("c6", CacheOperationStatus.SUCCESS, "7", 0xDEADBEEFL));
        assertEncodeParity(BidiHash.of("c6", CacheOperationStatus.UNKNOWN_CACHE, "missing", 0L));
    }

    @Test
    void timersEncodeParity() {
        assertEncodeParity(BidiTimers.of("c6", CacheOperationStatus.SUCCESS,
                List.of(new BidiTimers.TimerEntry("CACHE", "7", "k", 123456789L)), true));
    }

    @Test
    void subscribeAckEncodeParity() {
        assertEncodeParity(BidiSubscribeAck.of("c7", List.of("7", "8")));
        assertEncodeParity(BidiSubscribeAck.of("c7", List.of()));
    }

    @Test
    void bulkResponseEncodeParity() {
        assertEncodeParity(BidiBulkResponse.of("c8",
                List.of(new CacheOperationResponse("r1", CacheOperationStatus.SUCCESS, "7", "k", "v")), true));
    }

    @Test
    void commandDecodeParity() {
        assertDecodeParity("""
                {"type":"command","op":"ADD_CACHE_ENTRY","correlationId":"c1","cacheId":"7","key":"k","value":"v","ttl":5000}""");
    }

    @Test
    void counterCommandDecodeParity() {
        assertDecodeParity("""
                {"type":"command","op":"INCREMENT_COUNTER_ENTRY","correlationId":"c2","cacheId":"counters","key":"hits","counterValue":3}""");
    }

    @Test
    void subscribeDecodeParity() {
        assertDecodeParity("""
                {"type":"subscribe","correlationId":"s1","counters":false,"sendSnapshot":true,"caches":[{"cacheId":"7","key":null,"mode":"FULL"},{"cacheId":"8","key":"k","mode":"PATCH"}]}""");
    }

    @Test
    void subscribeMissingModeDecodeParity() {
        assertDecodeParity("""
                {"type":"subscribe","correlationId":"s2","counters":false,"sendSnapshot":false,"caches":[{"cacheId":"7","key":"k"}]}""");
    }

    @Test
    void unsubscribeDecodeParity() {
        assertDecodeParity("""
                {"type":"unsubscribe","correlationId":"u1","counters":true,"cacheId":"9"}""");
    }

    @Test
    void bulkDecodeParity() {
        assertDecodeParity("""
                {"type":"bulk","correlationId":"b1","operations":[{"operationType":"ADD_ITEM","cacheId":"7","key":"k1","value":"v1","ttl":1000},{"operationType":"INCREMENT_COUNTER","cacheId":"counters","key":"hits","counterValue":5}]}""");
    }

    @Test
    void unusuallyWrittenBulkDecodeParity() {
        assertDecodeParity("""
                {"type":"bulk","operations":[{"operationType":"ADD_ITEM","key":"a\\n\\u20AC","value":5,"unknown":[1]},{"cacheId":"7"}]}""");
        assertDecodeParity("""
                {"type":"bulk","correlationId":"b1","unknown":{"operations":[]}}""");
    }

    @Test
    void unknownFieldsIgnoredDecodeParity() {
        assertDecodeParity("""
                {"type":"command","op":"ADD_CACHE_ENTRY","correlationId":"c1","cacheId":"7","key":"k","value":"v","unknownScalar":"x","unknownObject":{"a":1},"unknownArray":[1,2,3]}""");
    }

    @Test
    void multibyteValueDecodeParity() {
        assertDecodeParity("""
                {"type":"command","op":"ADD_CACHE_ENTRY","correlationId":"c1","cacheId":"7","key":"naïve","value":"café ☕","ttl":5000}""");
    }

    @Test
    void rejectsMalformed() {
        assertThrows(BidiProtocolException.class, () -> dsl.parse("{not json"));
        assertThrows(BidiProtocolException.class, () -> dsl.parse("{not json".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMissingType() {
        assertThrows(BidiProtocolException.class, () -> dsl.parse("{\"correlationId\":\"c1\"}"));
    }

    @Test
    void rejectsUnknownType() {
        assertThrows(BidiProtocolException.class, () -> dsl.parse("{\"type\":\"nonsense\",\"correlationId\":\"c1\"}"));
    }

    @Test
    void rejectsUnknownOp() {
        assertThrows(BidiProtocolException.class,
                () -> dsl.parse("{\"type\":\"command\",\"op\":\"FLY_TO_THE_MOON\",\"correlationId\":\"c1\"}"));
    }

    @Test
    void flyweightResetPreventsFieldLeakAcrossFrames() {
        // Decode a subscribe that sets caches + counters=true on the per-thread flyweight...
        var subscribe = assertInstanceOf(BidiSubscribe.class, dsl.parse("""
                {"type":"subscribe","correlationId":"s1","counters":true,"sendSnapshot":true,"caches":[{"cacheId":"7","mode":"PATCH"}]}"""));
        assertEquals(1, subscribe.caches().size());

        // ...then an unsubscribe with no counters field must not inherit the earlier true.
        var unsubscribe = assertInstanceOf(BidiUnsubscribe.class, dsl.parse("""
                {"type":"unsubscribe","correlationId":"u1","cacheId":"9"}"""));
        assertFalse(unsubscribe.counters(), "counters leaked from the previous frame");

        // ...and a subscribe with no caches field must not inherit the earlier list.
        var subscribeNoCaches = assertInstanceOf(BidiSubscribe.class, dsl.parse("""
                {"type":"subscribe","correlationId":"s2","counters":false,"sendSnapshot":false}"""));
        assertNull(subscribeNoCaches.caches(), "caches leaked from the previous frame");
    }

    // Everything that JSON escapes, and text of each UTF-8 length
    private static final String AWKWARD = "\u0000\u0001\b\t\n\u000b\f\r\u001f \"\\/~\u007f\u0080é\u2028☕\ud7ff\ue000{\"a\":[1]}";

    @Test
    void decodedCommandResponseParity() {
        for (var value : Arrays.asList(null, "", AWKWARD, ReusableBytes.build(AWKWARD), new ReusableBytes(),
                ReusableString.build(AWKWARD), 42L, counter(Long.MIN_VALUE))) {
            assertParity(codec -> codec.encodeCommandResponse("c\"1", CacheOperationStatus.SUCCESS, "7", value, value));
            assertParity(codec -> codec.encodeCommandResponse(null, null, value, null, value));
        }
    }

    @Test
    void decodedStreamUpdateParity() {
        var requestId = new RequestId();
        requestId.wrapRequestId(new UnsafeBuffer(AWKWARD.getBytes(StandardCharsets.UTF_8)));
        for (var value : Arrays.asList(null, AWKWARD, ReusableBytes.build(AWKWARD), 42L, 7, counter(-42))) {
            assertParity(codec -> codec.encodeStreamUpdate(StreamingUpdate.of(ReusableBytes.build("caché"),
                    CacheUpdateEvent.EventType.ADD_ITEM, ReusableBytes.build("k\n"), value, requestId)));
        }
        assertParity(codec -> codec.encodeStreamUpdate(StreamingUpdate.of("7", CacheUpdateEvent.EventType.CLEAR_CACHE,
                null, null, "corr1")));
    }

    @Test
    void decodedEntriesParity() {
        for (int size : new int[]{0, 1, 3, 120}) {
            var decoded = new LinkedHashMap<Object, Object>();
            for (int i = 0; i < size; i++) {
                decoded.put(ReusableBytes.build("k\"" + i),
                        i % 7 == 0 ? null : i % 2 == 0 ? ReusableBytes.build(AWKWARD + i) : counter(-i));
            }
            assertParity(codec -> codec.encodeEntries("c1", CacheOperationStatus.SUCCESS, ReusableBytes.build("7"),
                    decoded::forEach, size > 1, -9L));
        }
    }

    @Test
    void decodedStatsParity() {
        for (int size = 0; size < 3; size++) {
            var result = new CacheStatsResult<ReusableBytes>();
            for (int i = 0; i < size; i++) {
                var stats = new CacheStats<>(ReusableBytes.build(AWKWARD + i));
                stats.addedCount = i;
                stats.removedCount = -1;
                stats.clearedCount = 3;
                stats.size = Long.MAX_VALUE;
                result.getStats().add(stats);
            }
            assertParity(codec -> codec.encodeStats("c1", result));
        }
    }

    @Test
    void decodedTimersParity() {
        for (int size = 0; size < 3; size++) {
            var result = new AllTimersResult<ReusableBytes, ReusableBytes>();
            result.setEndOfBatch(size == 1);
            for (int i = 0; i < size; i++) {
                var timer = new TimerDetails<>(ReusableBytes.build("7"), ReusableBytes.build(AWKWARD));
                timer.timerType = i == 0 ? TimerType.CACHE : TimerType.COUNTER;
                timer.deadline = 123456789L * i;
                result.getTimers().add(timer);
            }
            assertParity(codec -> codec.encodeTimers("c1", result));
        }
    }

    @Test
    void decodedBulkResponseParity() {
        for (int size = 0; size < 3; size++) {
            var result = new BulkCacheOpsResult<>(ReusableBytes::new, ReusableBytes::new, ReusableBytes::new);
            result.setEndOfBatch(size == 1);
            for (int i = 0; i < size; i++) {
                result.addOperationResult(i == 0 ? CacheOperationStatus.SUCCESS : CacheOperationStatus.UNKNOWN_KEY,
                        "r" + AWKWARD, ReusableBytes.build("7"), ReusableBytes.build("k" + i), ReusableBytes.build(AWKWARD));
            }
            assertParity(codec -> codec.encodeBulkResponse("c1", result));
        }
    }

    @Test
    void textThatIsNotUtf8IsReplacedLikeAString() {
        for (var hex : new String[]{"80", "61FF62", "C3", "C0AF", "E0809F", "EDA080", "F08080AF", "F4908080", "F5808080", "E298", "22C328", "F09F98"}) {
            var bytes = new ReusableBytes();
            bytes.copyFrom(new UnsafeBuffer(HexFormat.of().parseHex(hex)));
            assertParity(codec -> codec.encodeCommandResponse("c1", CacheOperationStatus.SUCCESS, "7", "k", bytes));
        }
    }

    @Test
    void textInADirectBufferIsEncoded() {
        var direct = new UnsafeBuffer(ByteBuffer.allocateDirect(256));
        int length = direct.putStringWithoutLengthUtf8(10, AWKWARD);
        var bytes = new ReusableBytes();
        bytes.wrap(direct, 10, length);
        assertParity(codec -> codec.encodeCommandResponse("c1", CacheOperationStatus.SUCCESS, "7", "k", bytes));
        assertParity(codec -> codec.encodeCommandResponse("c1", CacheOperationStatus.SUCCESS, "7", "k", ReusableBytes.build("x".repeat(200_000))));
    }

    @Test
    void bytesEncodeLikeTheirText() {
        // Not compared with Jackson, which writes an emoji as two escapes
        for (int codePoint = 0; codePoint <= Character.MAX_CODE_POINT; codePoint += codePoint < 0x3000 ? 1 : 211) {
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                continue;
            }
            var text = "a" + Character.toString(codePoint) + "b";
            assertArrayEquals(dsl.encodeCommandResponse("c1", CacheOperationStatus.SUCCESS, "7", "k", text),
                    dsl.encodeCommandResponse("c1", CacheOperationStatus.SUCCESS, "7", "k", ReusableBytes.build(text)),
                    () -> "U+" + Integer.toHexString(text.codePointAt(1)));
        }
    }

    private void assertParity(Function<BidiCodec, byte[]> encoding) {
        assertEquals(new String(encoding.apply(jackson), StandardCharsets.UTF_8),
                new String(encoding.apply(dsl), StandardCharsets.UTF_8));
    }

    private static ReusableLong counter(long value) {
        var counter = new ReusableLong();
        counter.set(value);
        return counter;
    }
}
