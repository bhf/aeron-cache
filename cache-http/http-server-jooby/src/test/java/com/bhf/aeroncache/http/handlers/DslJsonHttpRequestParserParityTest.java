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
import com.bhf.aeroncache.models.bulk.requests.BulkOpsRequest;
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
 * Pins the dsl-json request parser arm to the Jackson databinding it is an A/B alternative to, by replaying the
 * same scenarios {@code HttpRequestParsersTest} pins for the Jackson arm: for each well-formed body the dsl-json
 * parser must produce the record {@code ObjectMapper} would, and the deliberate differences from databinding -
 * field-order tolerance, and rejection of an unknown field or of a structured value where a scalar is expected -
 * must hold too, so the two arms are interchangeable in production and both map a bad body to a 400.
 */
class DslJsonHttpRequestParserParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DslJsonHttpRequestParser PARSER = new DslJsonHttpRequestParser();

    private static ByteArrayInputStream body(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    private static BulkCacheOpsRequest asRecord(BulkOpsRequest request) {
        return new BulkCacheOpsRequest(request.requestId(), request.operations().stream()
                .map(operation -> new CacheOperationRequest(operation.operationType(), operation.ttl(),
                        operation.counterValue(), operation.requestId(), operation.cacheId(), operation.key(),
                        operation.value()))
                .toList());
    }

    @Test
    void parsesPutItemAsJacksonWouldIncludingOpaqueJsonStringValue() throws Exception {
        // Arrange: the value is itself a JSON document carried as a string, the cache's pass-through contract.
        var json = "{\"key\":\"user:42\",\"value\":\"{\\\"name\\\":\\\"ada\\\",\\\"n\\\":1}\"}";

        // Act
        var parsed = PARSER.parsePutItem(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, PutItemRequest.class), parsed);
        assertEquals("{\"name\":\"ada\",\"n\":1}", parsed.value());
    }

    @Test
    void parsesPutTimedItemAsJacksonWould() throws Exception {
        // Arrange
        var json = "{\"key\":\"k\",\"value\":\"v\",\"ttl\":60000}";

        // Act
        var parsed = PARSER.parsePutTimedItem(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, PutTimedItemRequest.class), parsed);
        assertEquals(60000L, parsed.ttl());
    }

    @Test
    void parsesPatchItemAsJacksonWould() throws Exception {
        // Arrange
        var json = "{\"value\":\"{\\\"status\\\":\\\"active\\\"}\"}";

        // Act
        var parsed = PARSER.parsePatchItem(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, PatchItemRequest.class), parsed);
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
        assertEquals(MAPPER.readValue(putJson, PutCounterRequest.class), PARSER.parsePutCounter(body(putJson)));
        assertEquals(MAPPER.readValue(timedJson, PutTimedCounterRequest.class), PARSER.parsePutTimedCounter(body(timedJson)));
        assertEquals(MAPPER.readValue(incJson, IncrementCounterRequest.class), PARSER.parseIncrementCounter(body(incJson)));
        assertEquals(MAPPER.readValue(decJson, DecrementCounterRequest.class), PARSER.parseDecrementCounter(body(decJson)));
        assertEquals(MAPPER.readValue(setJson, SetCounterRequest.class), PARSER.parseSetCounter(body(setJson)));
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
        var parsed = PARSER.parseBulkCacheOps(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, BulkCacheOpsRequest.class), asRecord(parsed));
        assertEquals(3, parsed.operations().size());
        assertEquals(BulkOperationType.REMOVE_ITEM, parsed.operations().get(2).operationType());
        assertNull(parsed.operations().get(2).value());
    }

    @Test
    void toleratesFieldOrder() throws Exception {
        // Arrange: the declared fields in a different order than the record.
        var json = "{\"value\":\"v\",\"key\":\"k\"}";

        // Act + Assert
        assertEquals(new PutItemRequest("k", "v"), PARSER.parsePutItem(body(json)));
    }

    @Test
    void rejectsUnknownFieldLikeDatabinding() {
        // Arrange: a body whose only field is unknown; the parser must reject it so the handler returns a 400.
        var json = "{\"wrongFieldName\":1}";

        // Act + Assert
        assertThrows(Exception.class, () -> PARSER.parsePutItem(body(json)));
    }

    @Test
    void rejectsUnknownFieldInBulkOps() {
        // Arrange
        var json = "{\"wrongFieldName\":1}";

        // Act + Assert
        assertThrows(Exception.class, () -> PARSER.parseBulkCacheOps(body(json)));
    }

    @Test
    void rejectsUnknownFieldInsideBulkOperation() {
        // Arrange: a well-formed envelope but an unknown field inside one operation object.
        var json = "{\"requestId\":\"b\",\"operations\":[{\"operationType\":\"ADD_ITEM\",\"bogus\":1}]}";

        // Act + Assert
        assertThrows(Exception.class, () -> PARSER.parseBulkCacheOps(body(json)));
    }

    @Test
    void readsExplicitNullValueAsNull() throws Exception {
        // Arrange
        var json = "{\"key\":\"k\",\"value\":null}";

        // Act
        var parsed = PARSER.parsePutItem(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, PutItemRequest.class), parsed);
        assertNull(parsed.value());
    }

    @Test
    void rejectsNonObjectBody() {
        // Arrange
        var json = "[1,2,3]";

        // Act + Assert
        assertThrows(Exception.class, () -> PARSER.parsePutItem(body(json)));
    }

    @Test
    void rejectsStructuredValueWhereScalarExpected() {
        // Arrange: value as a JSON object, which the String-typed schema cannot accept.
        var json = "{\"key\":\"k\",\"value\":{\"nested\":true}}";

        // Act + Assert
        assertThrows(Exception.class, () -> PARSER.parsePutItem(body(json)));
    }

    @Test
    void parsesEmptyObject() throws Exception {
        // Arrange: an empty body yields an all-default record, as databinding would.
        var json = "{}";

        // Act + Assert
        assertEquals(MAPPER.readValue(json, PatchItemRequest.class), PARSER.parsePatchItem(body(json)));
    }

    @Test
    void parsesEmptyOperationsArray() throws Exception {
        // Arrange
        var json = "{\"requestId\":\"b\",\"operations\":[]}";

        // Act
        var parsed = PARSER.parseBulkCacheOps(body(json));

        // Assert
        assertEquals(MAPPER.readValue(json, BulkCacheOpsRequest.class), asRecord(parsed));
        assertEquals(0, parsed.operations().size());
    }

    @Test
    void parsesUnusuallyWrittenBulkOpsAsJacksonWould() throws Exception {
        // Arrange: numbers as text and an operation with no type, after some text with escapes in it.
        var json = "{\"requestId\":7,\"operations\":["
                + "{\"operationType\":\"ADD_ITEM\",\"key\":\"a\\n\\u20AC\",\"value\":5},"
                + "{\"cacheId\":\"c\",\"value\":true}]}";

        // Act
        var parsed = PARSER.parseBulkCacheOps(body(json));

        // Assert
        assertEquals("7", parsed.requestId());
        assertEquals("a\n\u20AC", parsed.operations().get(0).key());
        assertEquals("5", parsed.operations().get(0).value());
        assertEquals(BulkOperationType.NONE, parsed.operations().get(1).operationType());
        assertEquals("true", parsed.operations().get(1).value());
    }

    @Test
    void parsesCounterBatchOperationTypes() throws Exception {
        // Arrange
        var operations = List.of(
                new CacheOperationRequest(BulkOperationType.SET_COUNTER, 0, 11, "r1", "cc", "k", ""),
                new CacheOperationRequest(BulkOperationType.INCREMENT_COUNTER, 0, 4, "r2", "cc", "k", ""));
        var expected = new BulkCacheOpsRequest("batch-counters", operations);
        var json = MAPPER.writeValueAsString(expected);

        // Act + Assert
        assertEquals(expected, asRecord(PARSER.parseBulkCacheOps(body(json))));
    }
}
