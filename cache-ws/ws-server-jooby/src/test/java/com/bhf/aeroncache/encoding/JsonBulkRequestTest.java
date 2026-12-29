package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BytesCacheOperation;
import com.bhf.aeroncache.models.bulk.requests.CacheOperation;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.ws.bidi.BidiMessageCodec;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulk;
import org.agrona.DirectBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Checks requests read as bytes against what the general, Jackson-based parser makes of them. */
class JsonBulkRequestTest {

    private static final BidiMessageCodec GENERAL_PARSER = new BidiMessageCodec();

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":1000,\"counterValue\":0,\"requestId\":\"r\",\"cacheId\":\"7\",\"key\":\"k\",\"value\":\"v\"}",
            "{\"operationType\":\"REMOVE_ITEM\",\"cacheId\":\"7\",\"key\":\"k\",\"value\":null,\"requestId\":\"\"}",
            "{\"value\":\"{\\\"a\\\":[1,\\\"\\\\\\\\\\\"]}\",\"operationType\":\"ADD_ITEM\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\b\\f\\n\\r\\t\\/\\\\ \\u0000\\u001F\\u007f\\u0080\\u07FF\\u0800\\ud7ff\\uE000\\uffff\\uD83D\\uDE00\\uDBFF\\uDFFF end\"}",
            "{\"operationType\":\"ADD_ITEM\",\"key\":\"caf\u00e9 \u20ac \ud83d\ude00\",\"value\":\"\u00e9\\n\u20ac\\u00e9\ud83d\ude00\"}",
            "{ \"operationType\" :\t\"INCREMENT_COUNTER\" ,\r\n \"counterValue\" : -999999999999999999 , \"ttl\" : 0 }",
            "{\"operationType\":\"ADD_ITEM\",\"key\":\"first\\n\",\"key\":\"last\"}",
    })
    void readsWhatTheGeneralParserReads(String operation) {
        assertSameAsGeneralParser(frame(operation));
        assertSameAsGeneralParser(frame(operation + " , " + operation + ",{\"operationType\":\"NONE\"}"));
    }

    @Test
    void readsEveryOperationType() {
        for (var type : BulkOperationType.values()) {
            assertSameAsGeneralParser(frame("{\"operationType\":\"" + type + "\"}"));
        }
    }

    @Test
    void readsNoOperations() {
        assertSameAsGeneralParser(frame(""));
        assertEquals(List.of(), JsonBulkRequest.parseBody(utf8("{}")).operations());
    }

    @Test
    void readsTheRequestId() {
        assertEquals("b\n1", JsonBulkRequest.parseBody(utf8("{\"operations\":[],\"requestId\":\"b\\n1\"}")).requestId());
        assertNull(JsonBulkRequest.parseBody(utf8("{\"operations\":[],\"requestId\":null}")).requestId());
        assertNull(JsonBulkRequest.parseBody(utf8("{\"operations\":[]}")).requestId());
        assertEquals("c1", JsonBulkRequest.parseFrame(utf8("{\"type\":\"bulk\",\"correlationId\":\"c1\"}")).requestId());
    }

    @Test
    void readsRandomText() {
        var random = new Random(42);
        for (int i = 0; i < 2_000; i++) {
            var text = new StringBuilder();
            for (int length = random.nextInt(12); length > 0; length--) {
                text.append(randomCharacter(random));
            }
            assertSameAsGeneralParser(frame("{\"key\":\"" + text + "\",\"operationType\":\"ADD_ITEM\",\"value\":\"" + text + "\"}"));
        }
    }

    /** One character as JSON text: plain if it can be, or as either kind of escape. */
    private static String randomCharacter(Random random) {
        int codePoint;
        do {
            codePoint = random.nextInt(random.nextBoolean() ? 0x80 : Character.MAX_CODE_POINT + 1);
        } while (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE);
        if (codePoint == '"' || codePoint == '\\') {
            return "\\" + (char) codePoint;
        }
        if (codePoint >= ' ' && random.nextBoolean()) {
            return Character.toString(codePoint);
        }
        var escaped = new StringBuilder();
        for (char unit : Character.toChars(codePoint)) {
            escaped.append(String.format(random.nextBoolean() ? "\\u%04x" : "\\u%04X", (int) unit));
        }
        return escaped.toString();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "null",
            "[]",
            "{\"type\":\"bulk\",\"operations\":null}",
            "{\"type\":\"bulk\",\"operations\":{}}",
            "{\"type\":\"bulk\",\"unknown\":1}",
            "{\"type\":\"bulk\",\"operations\":[",
            "{\"type\":\"bulk\",\"operations\":[]",
            "{\"type\":\"bulk\",\"operations\":[],}",
            "{\"type\":\"bulk\" \"operations\":[]}",
    })
    void leavesUnusualRequests(String json) {
        assertLeftIntact(utf8(json));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1",
            "null",
            "{}",
            "{\"key\":\"k\"}",
            "{\"operationType\":null}",
            "{\"operationType\":\"UNKNOWN\"}",
            "{\"operationType\":\"ADD_ITEM\",\"unknown\":\"x\"}",
            "{\"operationType\":\"ADD_ITEM\",\"k\\u0065y\":\"x\"}",
            "{\"operationType\":\"ADD_ITEM\",null:\"x\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":1}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":true}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":{}}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":nul}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\x\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\u12g4\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\uD83D\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\uD83Dx\\uDE00\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\uD83D\\u0041\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"\\uDE00\"}",
            "{\"operationType\":\"ADD_ITEM\",\"value\":\"a\tb\"}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":\"5\"}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":null}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":1.5}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":1e3}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":01}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":-}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":}",
            "{\"operationType\":\"ADD_ITEM\",\"ttl\":9223372036854775807}",
            "{\"operationType\":\"ADD_ITEM\",}",
            "{\"operationType\":\"ADD_ITEM\"",
    })
    void leavesUnusualOperations(String operation) {
        // The escapes before the unusual part must still be there for a general parser
        assertLeftIntact(frame("{\"operationType\":\"ADD_ITEM\",\"value\":\"a\\n\\u20AC\"}," + operation));
    }

    @Test
    void leavesInvalidUtf8() {
        var json = frame("{\"operationType\":\"ADD_ITEM\",\"value\":\"?\"}");
        for (int i = 0; i < json.length; i++) {
            if (json[i] == '?') {
                json[i] = (byte) 0xFF;
            }
        }
        assertLeftIntact(json);
    }

    @Test
    void leavesARequestCutShortAnywhere() {
        var json = frame("{\"operationType\":\"ADD_ITEM\",\"ttl\":12,\"value\":\"\\uD83D\\uDE00\\n\",\"key\":null}");
        for (int length = 0; length < json.length; length++) {
            assertLeftIntact(Arrays.copyOf(json, length));
        }
    }

    private static byte[] frame(String operations) {
        return utf8("{\"type\":\"bulk\",\"correlationId\":\"c1\",\"operations\":[" + operations + "]}");
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertLeftIntact(byte[] json) {
        var original = json.clone();
        assertNull(JsonBulkRequest.parseFrame(json));
        assertArrayEquals(original, json);
    }

    private static void assertSameAsGeneralParser(byte[] frame) {
        var expected = ((BidiBulk) GENERAL_PARSER.parse(frame)).operations();
        var request = JsonBulkRequest.parseFrame(frame);

        assertNotNull(request, () -> "Not read: " + new String(frame, StandardCharsets.UTF_8));
        assertEquals(expected, request.operations().stream().map(JsonBulkRequestTest::asRecord).toList());
        for (int i = 0; i < expected.size(); i++) {
            assertSameBytes(expected.get(i), request.operations().get(i));
        }
    }

    private static CacheOperationRequest asRecord(CacheOperation operation) {
        return new CacheOperationRequest(operation.operationType(), operation.ttl(), operation.counterValue(),
                operation.requestId(), operation.cacheId(), operation.key(), operation.value());
    }

    private static void assertSameBytes(CacheOperation expected, BytesCacheOperation actual) {
        // Views of the same operation have to be usable together
        var requestId = actual.requestIdBytes();
        var cacheId = actual.cacheIdBytes();
        var key = actual.keyBytes();
        var value = actual.valueBytes();
        assertHolds(expected.requestId(), requestId);
        assertHolds(expected.cacheId(), cacheId);
        assertHolds(expected.key(), key);
        assertHolds(expected.value(), value);
    }

    private static void assertHolds(String expected, DirectBuffer view) {
        var bytes = new byte[view.capacity()];
        view.getBytes(0, bytes);
        assertArrayEquals(utf8(expected == null ? "" : expected), bytes);
    }
}
