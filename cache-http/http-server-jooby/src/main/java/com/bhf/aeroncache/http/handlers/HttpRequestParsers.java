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
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming parsers for the fixed-schema inbound request bodies on the HTTP gateway's hot write paths.
 *
 * <p>These replace {@code ObjectReader.readValue(...)} / {@code ctx.body(Class)} databinding. Databinding
 * allocates a fresh {@code DeserializationContext} on every call (and, via the default body handler, a
 * non-pooled parser), which an allocation profile of the Jooby gateway showed dominating the put path. The
 * request shapes here are a handful of flat, known fields, so pulling them straight off a streaming
 * {@link JsonParser} avoids the databind machinery entirely while keeping Jackson's tokeniser and string
 * unescaping.</p>
 *
 * <p>All parsers share one {@link JsonFactory} configured with a lock-free {@link JsonRecyclerPools}
 * recycler pool, so the parser's internal read buffers are recycled across requests and across the Jooby
 * worker threads that call in here. The parsers are tolerant of field order but, matching the databind
 * default ({@code FAIL_ON_UNKNOWN_PROPERTIES}) they replace, reject an unknown field; they also reject a
 * structured value (object/array) where a scalar is expected. On any such malformed input they throw
 * {@link IOException}, so the callers' existing catch blocks map a bad body to a 400, which the HTTP
 * contract tests assert.</p>
 */
public final class HttpRequestParsers {

    private static final JsonFactory FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .build();

    private HttpRequestParsers() {
    }

    public static PutItemRequest parsePutItem(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            String value = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "value" -> value = readString(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new PutItemRequest(key, value);
        }
    }

    public static PutTimedItemRequest parsePutTimedItem(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            String value = null;
            long ttl = 0;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "value" -> value = readString(p);
                    case "ttl" -> ttl = readLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new PutTimedItemRequest(key, value, ttl);
        }
    }

    public static PatchItemRequest parsePatchItem(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String value = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                if ("value".equals(field)) {
                    value = readString(p);
                } else {
                    throw new IOException("Unknown field: " + field);
                }
            }
            return new PatchItemRequest(value);
        }
    }

    public static PutCounterRequest parsePutCounter(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            Long value = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "value" -> value = readBoxedLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new PutCounterRequest(key, value);
        }
    }

    public static PutTimedCounterRequest parsePutTimedCounter(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            Long value = null;
            long ttl = 0;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "value" -> value = readBoxedLong(p);
                    case "ttl" -> ttl = readLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new PutTimedCounterRequest(key, value, ttl);
        }
    }

    public static IncrementCounterRequest parseIncrementCounter(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            Long amount = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "amount" -> amount = readBoxedLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new IncrementCounterRequest(key, amount);
        }
    }

    public static DecrementCounterRequest parseDecrementCounter(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            Long amount = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "amount" -> amount = readBoxedLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new DecrementCounterRequest(key, amount);
        }
    }

    public static SetCounterRequest parseSetCounter(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String key = null;
            Long value = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "key" -> key = readString(p);
                    case "value" -> value = readBoxedLong(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new SetCounterRequest(key, value);
        }
    }

    public static BulkCacheOpsRequest parseBulkCacheOps(InputStream body) throws IOException {
        try (JsonParser p = startObject(body)) {
            String requestId = null;
            List<CacheOperationRequest> operations = null;
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "requestId" -> requestId = readString(p);
                    case "operations" -> operations = parseOperations(p);
                    default -> throw new IOException("Unknown field: " + field);
                }
            }
            return new BulkCacheOpsRequest(requestId, operations == null ? List.of() : operations);
        }
    }

    private static List<CacheOperationRequest> parseOperations(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return List.of();
        }
        if (token != JsonToken.START_ARRAY) {
            throw new IOException("Expected 'operations' to be an array");
        }
        List<CacheOperationRequest> operations = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) {
            operations.add(parseOperation(p));
        }
        return operations;
    }

    private static CacheOperationRequest parseOperation(JsonParser p) throws IOException {
        if (p.currentToken() != JsonToken.START_OBJECT) {
            throw new IOException("Expected a bulk operation object");
        }
        BulkOperationType operationType = BulkOperationType.NONE;
        long ttl = 0;
        long counterValue = 0;
        String requestId = null;
        String cacheId = null;
        String key = null;
        String value = null;
        while (p.nextToken() != JsonToken.END_OBJECT) {
            String field = p.currentName();
            p.nextToken();
            switch (field) {
                case "operationType" -> {
                    String name = readString(p);
                    operationType = name == null ? BulkOperationType.NONE : BulkOperationType.valueOf(name);
                }
                case "ttl" -> ttl = readLong(p);
                case "counterValue" -> counterValue = readLong(p);
                case "requestId" -> requestId = readString(p);
                case "cacheId" -> cacheId = readString(p);
                case "key" -> key = readString(p);
                case "value" -> value = readString(p);
                default -> throw new IOException("Unknown field: " + field);
            }
        }
        return new CacheOperationRequest(operationType, ttl, counterValue, requestId, cacheId, key, value);
    }

    /**
     * Open a parser over the body and position it on the opening {@code {} of the root object, so callers
     * can loop fields immediately. The parser is returned open; callers own closing it (try-with-resources).
     */
    private static JsonParser startObject(InputStream body) throws IOException {
        JsonParser p = FACTORY.createParser(body);
        try {
            if (p.nextToken() != JsonToken.START_OBJECT) {
                throw new IOException("Expected a JSON object");
            }
        } catch (IOException | RuntimeException e) {
            p.close();
            throw e;
        }
        return p;
    }

    /**
     * Read a scalar string field value the parser is positioned on. {@code null} for a JSON null; a scalar
     * (string, number, boolean) is coerced to its text as databinding would; a structured object/array is
     * rejected, matching the scalar contract of these fields.
     */
    private static String readString(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new IOException("Expected a scalar value");
        }
        return p.getValueAsString();
    }

    /**
     * Read a primitive {@code long} field value. A JSON null (or absent, never reaching here) yields 0, as
     * databinding leaves a primitive at its default; a structured value is rejected.
     */
    private static long readLong(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return 0L;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new IOException("Expected a numeric value");
        }
        return p.getValueAsLong();
    }

    /**
     * Read a boxed {@code Long} field value: {@code null} for a JSON null, otherwise the numeric value.
     */
    private static Long readBoxedLong(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new IOException("Expected a numeric value");
        }
        return p.getValueAsLong();
    }
}
