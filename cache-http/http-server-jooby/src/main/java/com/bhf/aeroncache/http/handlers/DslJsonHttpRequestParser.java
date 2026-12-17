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
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonReader;
import com.dslplatform.json.NumberConverter;
import com.dslplatform.json.runtime.Settings;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * A dsl-json implementation of the HTTP request parser, for an allocation A/B against the hand-rolled
 * streaming-Jackson {@link HttpRequestParsers}. It is behaviourally identical on every well-formed and
 * realistic body (pinned against databinding by the parser parity tests); only the allocation profile differs.
 *
 * <p>Each body is pulled field-by-field off a per-thread dsl-json {@link JsonReader}, exactly as the Jackson
 * parser pulls tokens off a {@code JsonParser}: fields in any order, each scalar read as its native type, and -
 * matching the databind default these parsers replace - an unknown field or a structured value where a scalar
 * is expected rejected with an {@link IOException} (so the handlers map a bad body to a 400). Because the field
 * loop reads every key itself, rejecting an unknown one is simply the {@code default} of the switch; nothing is
 * bound onto a DTO, so no annotations on the request records and no generated binder (which would silently skip
 * unknowns) are involved.</p>
 *
 * <p><b>Scalar coercion.</b> The realistic and tested bodies send a JSON string for every string field and a
 * JSON number for every numeric field; those are matched byte-for-byte. For arm-equivalence a non-string
 * scalar in a string field is still coerced to text as databinding would ({@code true}/{@code false} and an
 * integer number), the one difference from the Jackson arm being a non-integer number or a string coerced into
 * a numeric field - pathological inputs absent from the HTTP API's own payloads, which this arm rejects as a
 * bad body rather than coercing.</p>
 *
 * <p>Thread-safety: the {@link DslJson} is safe for concurrent use; the per-thread reader isolates the mutable
 * scratch state across the Jooby worker threads that call in here.</p>
 */
public final class DslJsonHttpRequestParser implements HttpRequestParser {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    private static final ThreadLocal<JsonReader<Object>> READERS =
            ThreadLocal.withInitial(() -> DSL.newReader(new byte[0]));

    @Override
    public PutItemRequest parsePutItem(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        String value = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "value" -> value = readString(r);
                default -> throw unknownField(field);
            }
        }
        return new PutItemRequest(key, value);
    }

    @Override
    public PutTimedItemRequest parsePutTimedItem(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        String value = null;
        long ttl = 0;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "value" -> value = readString(r);
                case "ttl" -> ttl = readLong(r);
                default -> throw unknownField(field);
            }
        }
        return new PutTimedItemRequest(key, value, ttl);
    }

    @Override
    public PatchItemRequest parsePatchItem(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String value = null;
        while (nextField(r)) {
            String field = r.readKey();
            if ("value".equals(field)) {
                value = readString(r);
            } else {
                throw unknownField(field);
            }
        }
        return new PatchItemRequest(value);
    }

    @Override
    public PutCounterRequest parsePutCounter(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        Long value = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "value" -> value = readBoxedLong(r);
                default -> throw unknownField(field);
            }
        }
        return new PutCounterRequest(key, value);
    }

    @Override
    public PutTimedCounterRequest parsePutTimedCounter(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        Long value = null;
        long ttl = 0;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "value" -> value = readBoxedLong(r);
                case "ttl" -> ttl = readLong(r);
                default -> throw unknownField(field);
            }
        }
        return new PutTimedCounterRequest(key, value, ttl);
    }

    @Override
    public IncrementCounterRequest parseIncrementCounter(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        Long amount = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "amount" -> amount = readBoxedLong(r);
                default -> throw unknownField(field);
            }
        }
        return new IncrementCounterRequest(key, amount);
    }

    @Override
    public DecrementCounterRequest parseDecrementCounter(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        Long amount = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "amount" -> amount = readBoxedLong(r);
                default -> throw unknownField(field);
            }
        }
        return new DecrementCounterRequest(key, amount);
    }

    @Override
    public SetCounterRequest parseSetCounter(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String key = null;
        Long value = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "key" -> key = readString(r);
                case "value" -> value = readBoxedLong(r);
                default -> throw unknownField(field);
            }
        }
        return new SetCounterRequest(key, value);
    }

    @Override
    public BulkCacheOpsRequest parseBulkCacheOps(InputStream body) throws IOException {
        JsonReader<Object> r = startObject(body);
        String requestId = null;
        List<CacheOperationRequest> operations = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "requestId" -> requestId = readString(r);
                case "operations" -> operations = readOperations(r);
                default -> throw unknownField(field);
            }
        }
        return new BulkCacheOpsRequest(requestId, operations == null ? List.of() : operations);
    }

    private static List<CacheOperationRequest> readOperations(JsonReader<Object> r) throws IOException {
        if (r.wasNull()) {
            return List.of();
        }
        if (r.last() != '[') {
            throw new IOException("Expected 'operations' to be an array");
        }
        List<CacheOperationRequest> operations = new ArrayList<>();
        byte token = r.getNextToken();
        if (token == ']') {
            return operations;
        }
        while (true) {
            operations.add(readOperation(r));
            byte separator = r.getNextToken();
            if (separator == ',') {
                r.getNextToken();
                continue;
            }
            if (separator == ']') {
                return operations;
            }
            throw new IOException("Unexpected content in 'operations' array");
        }
    }

    private static CacheOperationRequest readOperation(JsonReader<Object> r) throws IOException {
        if (r.last() != '{') {
            throw new IOException("Expected a bulk operation object");
        }
        BulkOperationType operationType = BulkOperationType.NONE;
        long ttl = 0;
        long counterValue = 0;
        String requestId = null;
        String cacheId = null;
        String key = null;
        String value = null;
        while (nextField(r)) {
            String field = r.readKey();
            switch (field) {
                case "operationType" -> {
                    String name = readString(r);
                    operationType = name == null ? BulkOperationType.NONE : BulkOperationType.valueOf(name);
                }
                case "ttl" -> ttl = readLong(r);
                case "counterValue" -> counterValue = readLong(r);
                case "requestId" -> requestId = readString(r);
                case "cacheId" -> cacheId = readString(r);
                case "key" -> key = readString(r);
                case "value" -> value = readString(r);
                default -> throw unknownField(field);
            }
        }
        return new CacheOperationRequest(operationType, ttl, counterValue, requestId, cacheId, key, value);
    }

    /**
     * Read the whole body, position the reader on the opening {@code '{'} of the root object and verify it, so
     * callers can loop fields immediately with {@link #nextField(JsonReader)}.
     */
    private static JsonReader<Object> startObject(InputStream body) throws IOException {
        byte[] bytes = body.readAllBytes();
        JsonReader<Object> r = READERS.get().process(bytes, bytes.length);
        if (r.getNextToken() != '{') {
            throw new IOException("Expected a JSON object");
        }
        return r;
    }

    /**
     * Advance to the next field of the object the reader is inside, positioning it on that field's name quote.
     * Returns {@code false} at the closing {@code '}'}. Called with the reader on the opening {@code '{'} (first
     * call) or on the comma/brace after the previous field's value (subsequent calls).
     */
    private static boolean nextField(JsonReader<Object> r) throws IOException {
        byte token = r.getNextToken();
        if (token == '}') {
            return false;
        }
        if (token == ',') {
            token = r.getNextToken();
        }
        if (token != '"') {
            throw new IOException("Expected a field name");
        }
        return true;
    }

    /**
     * Read a scalar string field value the reader is positioned on. {@code null} for a JSON null; a scalar
     * (string, boolean, or integer number) is coerced to its text as databinding would; a structured
     * object/array is rejected, matching the scalar contract of these fields.
     */
    private static String readString(JsonReader<Object> r) throws IOException {
        if (r.wasNull()) {
            return null;
        }
        byte token = r.last();
        return switch (token) {
            case '"' -> r.readString();
            case '{', '[' -> throw new IOException("Expected a scalar value");
            case 't' -> {
                r.wasTrue();
                yield "true";
            }
            case 'f' -> {
                r.wasFalse();
                yield "false";
            }
            default -> Long.toString(NumberConverter.deserializeLong(r));
        };
    }

    /**
     * Read a primitive {@code long} field value. A JSON null yields 0, as databinding leaves a primitive at its
     * default; a structured value is rejected.
     */
    private static long readLong(JsonReader<Object> r) throws IOException {
        if (r.wasNull()) {
            return 0L;
        }
        rejectStructured(r);
        return NumberConverter.deserializeLong(r);
    }

    /**
     * Read a boxed {@code Long} field value: {@code null} for a JSON null, otherwise the numeric value.
     */
    private static Long readBoxedLong(JsonReader<Object> r) throws IOException {
        if (r.wasNull()) {
            return null;
        }
        rejectStructured(r);
        return NumberConverter.deserializeLong(r);
    }

    private static void rejectStructured(JsonReader<Object> r) throws IOException {
        byte token = r.last();
        if (token == '{' || token == '[') {
            throw new IOException("Expected a numeric value");
        }
    }

    private static IOException unknownField(String field) {
        return new IOException("Unknown field: " + field);
    }
}
