package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.requests.DecrementCounterRequest;
import com.bhf.aeroncache.http.requests.IncrementCounterRequest;
import com.bhf.aeroncache.http.requests.PatchItemRequest;
import com.bhf.aeroncache.http.requests.PutCounterRequest;
import com.bhf.aeroncache.http.requests.PutItemRequest;
import com.bhf.aeroncache.http.requests.PutTimedCounterRequest;
import com.bhf.aeroncache.http.requests.PutTimedItemRequest;
import com.bhf.aeroncache.http.requests.SetCounterRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pins the streaming request parsers to the Jackson databinding they replace. For each fixed-schema write
 * body the parser must produce the same record Jackson's {@code ObjectMapper} would, including when the hot
 * field is an opaque JSON-string value. Separate cases cover the parser's deliberate differences from
 * databinding: tolerance of field order and unknown fields, and rejection of malformed bodies (so the
 * handlers still map a bad body to a 400).
 */
class HttpRequestParsersTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ByteArrayInputStream body(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesPutItemAsJacksonWouldIncludingOpaqueJsonStringValue() throws Exception {
        // Arrange: the value is itself a JSON document carried as a string, the cache's pass-through contract.
        var json = "{\"key\":\"user:42\",\"value\":\"{\\\"name\\\":\\\"ada\\\",\\\"n\\\":1}\"}";

        // Act
        var streamed = HttpRequestParsers.parsePutItem(body(json));
        var databound = MAPPER.readValue(json, PutItemRequest.class);

        // Assert
        assertEquals(databound, streamed);
        assertEquals("{\"name\":\"ada\",\"n\":1}", streamed.value());
    }

    @Test
    void parsesPutTimedItemAsJacksonWould() throws Exception {
        // Arrange
        var json = "{\"key\":\"k\",\"value\":\"v\",\"ttl\":60000}";

        // Act
        var streamed = HttpRequestParsers.parsePutTimedItem(body(json));
        var databound = MAPPER.readValue(json, PutTimedItemRequest.class);

        // Assert
        assertEquals(databound, streamed);
        assertEquals(60000L, streamed.ttl());
    }

    @Test
    void parsesPatchItemAsJacksonWould() throws Exception {
        // Arrange
        var json = "{\"value\":\"{\\\"status\\\":\\\"active\\\"}\"}";

        // Act
        var streamed = HttpRequestParsers.parsePatchItem(body(json));
        var databound = MAPPER.readValue(json, PatchItemRequest.class);

        // Assert
        assertEquals(databound, streamed);
    }

    @Test
    void parsesCounterRequestsAsJacksonWould() throws Exception {
        // Arrange
        var putJson = "{\"key\":\"k\",\"value\":7}";
        var timedJson = "{\"key\":\"k\",\"value\":7,\"ttl\":500}";
        var incJson = "{\"key\":\"k\",\"amount\":3}";
        var decJson = "{\"key\":\"k\",\"amount\":2}";
        var setJson = "{\"key\":\"k\",\"value\":9}";

        // Act + Assert
        assertEquals(MAPPER.readValue(putJson, PutCounterRequest.class), HttpRequestParsers.parsePutCounter(body(putJson)));
        assertEquals(MAPPER.readValue(timedJson, PutTimedCounterRequest.class), HttpRequestParsers.parsePutTimedCounter(body(timedJson)));
        assertEquals(MAPPER.readValue(incJson, IncrementCounterRequest.class), HttpRequestParsers.parseIncrementCounter(body(incJson)));
        assertEquals(MAPPER.readValue(decJson, DecrementCounterRequest.class), HttpRequestParsers.parseDecrementCounter(body(decJson)));
        assertEquals(MAPPER.readValue(setJson, SetCounterRequest.class), HttpRequestParsers.parseSetCounter(body(setJson)));
    }

    @Test
    void parsesBulkCacheOpsAsJacksonWouldIncludingNullValueField() throws Exception {
        // Arrange: a mixed batch, one op carrying a null value (a remove), matching the client wire shape.
        var json = "{\"requestId\":\"batch-1\",\"operations\":["
                + "{\"operationType\":\"ADD_ITEM\",\"ttl\":0,\"counterValue\":0,\"requestId\":\"r1\",\"cacheId\":\"c\",\"key\":\"k1\",\"value\":\"v1\"},"
                + "{\"operationType\":\"ADD_COUNTER\",\"ttl\":0,\"counterValue\":5,\"requestId\":\"r2\",\"cacheId\":\"cc\",\"key\":\"k2\",\"value\":\"\"},"
                + "{\"operationType\":\"REMOVE_ITEM\",\"ttl\":0,\"counterValue\":0,\"requestId\":\"r3\",\"cacheId\":\"c\",\"key\":\"k1\",\"value\":null}"
                + "]}";

        // Act
        var streamed = HttpRequestParsers.parseBulkCacheOps(body(json));
        var databound = MAPPER.readValue(json, BulkCacheOpsRequest.class);

        // Assert
        assertEquals(databound, streamed);
        assertEquals(3, streamed.operations().size());
        assertEquals(BulkOperationType.REMOVE_ITEM, streamed.operations().get(2).operationType());
        assertNull(streamed.operations().get(2).value());
    }

    @Test
    void toleratesFieldOrder() throws Exception {
        // Arrange: the declared fields in a different order than the record.
        var json = "{\"value\":\"v\",\"key\":\"k\"}";

        // Act
        var streamed = HttpRequestParsers.parsePutItem(body(json));

        // Assert
        assertEquals(new PutItemRequest("k", "v"), streamed);
    }

    @Test
    void rejectsUnknownFieldLikeDatabinding() {
        // Arrange: a body whose only field is unknown, as the HTTP contract tests send to assert a 400.
        // Jackson databinding (FAIL_ON_UNKNOWN_PROPERTIES) rejected these; the parser must too, so the
        // handler maps it to a 400 rather than accepting an all-null record (or hanging on a null key).
        var json = "{\"wrongFieldName\":1}";

        // Act + Assert
        assertThrows(Exception.class, () -> HttpRequestParsers.parsePutItem(body(json)));
    }

    @Test
    void rejectsUnknownFieldInBulkOps() {
        // Arrange
        var json = "{\"wrongFieldName\":1}";

        // Act + Assert
        assertThrows(Exception.class, () -> HttpRequestParsers.parseBulkCacheOps(body(json)));
    }

    @Test
    void readsExplicitNullValueAsNull() throws Exception {
        // Arrange
        var json = "{\"key\":\"k\",\"value\":null}";

        // Act
        var streamed = HttpRequestParsers.parsePutItem(body(json));
        var databound = MAPPER.readValue(json, PutItemRequest.class);

        // Assert
        assertEquals(databound, streamed);
        assertNull(streamed.value());
    }

    @Test
    void rejectsNonObjectBody() {
        // Arrange
        var json = "[1,2,3]";

        // Act + Assert: a malformed body throws, so the handler's catch returns a 400.
        assertThrows(Exception.class, () -> HttpRequestParsers.parsePutItem(body(json)));
    }

    @Test
    void rejectsStructuredValueWhereScalarExpected() {
        // Arrange: value as a JSON object, which the String-typed schema cannot accept.
        var json = "{\"key\":\"k\",\"value\":{\"nested\":true}}";

        // Act + Assert
        assertThrows(Exception.class, () -> HttpRequestParsers.parsePutItem(body(json)));
    }

    @Test
    void parsesCounterBatchOperationTypes() throws Exception {
        // Arrange
        var operations = List.of(
                new CacheOperationRequest(BulkOperationType.SET_COUNTER, 0, 11, "r1", "cc", "k", ""),
                new CacheOperationRequest(BulkOperationType.INCREMENT_COUNTER, 0, 4, "r2", "cc", "k", ""));
        var expected = new BulkCacheOpsRequest("batch-counters", operations);
        var json = MAPPER.writeValueAsString(expected);

        // Act
        var streamed = HttpRequestParsers.parseBulkCacheOps(body(json));

        // Assert
        assertEquals(expected, streamed);
    }
}
