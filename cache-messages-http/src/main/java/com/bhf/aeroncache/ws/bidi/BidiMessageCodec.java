package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulk;
import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommand;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribe;
import com.bhf.aeroncache.ws.bidi.messages.BidiUnsubscribe;
import com.bhf.aeroncache.ws.bidi.messages.WsOp;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * JSON (de)serialization for the bidirectional websocket protocol: the transport-neutral codec seam for the
 * BIDI endpoint. Inbound frames are dispatched on their {@code type} discriminator to the matching
 * {@link BidiClientMessage} record; outbound {@link BidiServerMessage} frames are serialized to JSON text.
 *
 * <p>Inbound frames are decoded in a single pass with a streaming {@link JsonParser}, building the record
 * straight from tokens with no intermediate {@code JsonNode} tree. The parser factory is shared and uses a
 * {@link JsonRecyclerPools} pool. Unknown fields are ignored; a malformed frame, or a missing/unknown
 * {@code type}, {@code op} or {@code mode}, raises a {@link BidiProtocolException}.
 *
 * <p>Thread-safe: the parser factory is immutable and the outbound {@link ObjectMapper} is safe for
 * concurrent use once configured.
 */
public class BidiMessageCodec {

    private static final JsonFactory FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .build();

    private final ObjectMapper mapper;

    public BidiMessageCodec() {
        this(new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
    }

    public BidiMessageCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * Decode an inbound client frame.
     *
     * @param json the raw JSON text received on the websocket.
     * @return the decoded frame.
     * @throws BidiProtocolException if the JSON is malformed, the {@code type} is missing/unknown, or an
     *                               {@code op} is unknown.
     */
    public BidiClientMessage parse(String json) {
        try (JsonParser p = FACTORY.createParser(json)) {
            return decode(p);
        } catch (BidiProtocolException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new BidiProtocolException("Malformed JSON frame", e);
        }
    }

    /**
     * Decode an inbound client frame straight from its raw UTF-8 bytes, skipping the intermediate
     * {@code String}.
     *
     * <p>Jackson's {@link JsonParser} reads UTF-8 bytes natively (with JSON-spec encoding auto-detection), so
     * this avoids materialising the whole frame as a {@code String} on the websocket read path while decoding
     * identically to {@link #parse(String)} - the websocket handler hands the frame's bytes straight through
     * when the transport exposes them.</p>
     *
     * @param json the raw JSON bytes received on the websocket.
     * @return the decoded frame.
     * @throws BidiProtocolException if the JSON is malformed, the {@code type} is missing/unknown, or an
     *                               {@code op} is unknown.
     */
    public BidiClientMessage parse(byte[] json) {
        try (JsonParser p = FACTORY.createParser(json)) {
            return decode(p);
        } catch (BidiProtocolException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new BidiProtocolException("Malformed JSON frame", e);
        }
    }

    private static BidiClientMessage decode(JsonParser p) throws IOException {
        if (p.nextToken() != JsonToken.START_OBJECT) {
            throw new BidiProtocolException("Frame is not a JSON object");
        }

        String type = null;
        String correlationId = null;
        String cacheId = null;
        String key = null;
        String value = null;
        String opName = null;
        long ttl = 0;
        long counterValue = 0;
        boolean counters = false;
        boolean sendSnapshot = false;
        List<BidiSubscribe.CacheSelector> caches = null;
        List<CacheOperationRequest> operations = null;

        while (p.nextToken() != JsonToken.END_OBJECT) {
            String field = p.currentName();
            p.nextToken();
            switch (field) {
                case "type" -> type = readString(p);
                case "correlationId" -> correlationId = readString(p);
                case "op" -> opName = readString(p);
                case "cacheId" -> cacheId = readString(p);
                case "key" -> key = readString(p);
                case "value" -> value = readString(p);
                case "ttl" -> ttl = readLong(p);
                case "counterValue" -> counterValue = readLong(p);
                case "counters" -> counters = readBoolean(p);
                case "sendSnapshot" -> sendSnapshot = readBoolean(p);
                case "caches" -> caches = readSelectors(p);
                case "operations" -> operations = readOperations(p);
                // Unknown fields are ignored, matching the lenient databinding this replaces.
                default -> p.skipChildren();
            }
        }

        if (type == null) {
            throw new BidiProtocolException("Frame missing 'type' field");
        }
        return switch (type) {
            case BidiClientMessage.COMMAND ->
                    new BidiCommand(correlationId, parseOp(opName), cacheId, key, value, ttl, counterValue);
            case BidiClientMessage.SUBSCRIBE ->
                    new BidiSubscribe(correlationId, counters, sendSnapshot, caches);
            case BidiClientMessage.UNSUBSCRIBE ->
                    new BidiUnsubscribe(correlationId, counters, cacheId);
            case BidiClientMessage.BULK ->
                    new BidiBulk(correlationId, operations);
            default -> throw new BidiProtocolException("Unknown frame type '" + type + "'");
        };
    }

    /**
     * Encode an outbound server frame to JSON text.
     *
     * @param message the frame to serialize.
     * @return the JSON text to send on the websocket.
     * @throws BidiProtocolException if serialization fails.
     */
    public String write(BidiServerMessage message) {
        try {
            return mapper.writeValueAsString(message);
        } catch (Exception e) {
            throw new BidiProtocolException("Could not encode " + message.type() + " frame", e);
        }
    }

    private static WsOp parseOp(String opName) {
        if (opName == null) {
            return null;
        }
        try {
            return WsOp.valueOf(opName);
        } catch (IllegalArgumentException e) {
            throw new BidiProtocolException("Unknown op '" + opName + "'", e);
        }
    }

    private static List<BidiSubscribe.CacheSelector> readSelectors(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_ARRAY) {
            throw new BidiProtocolException("Expected 'caches' to be an array");
        }
        List<BidiSubscribe.CacheSelector> selectors = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) {
            selectors.add(readSelector(p));
        }
        return selectors;
    }

    private static BidiSubscribe.CacheSelector readSelector(JsonParser p) throws IOException {
        if (p.currentToken() != JsonToken.START_OBJECT) {
            throw new BidiProtocolException("Expected a cache selector object");
        }
        String cacheId = null;
        String key = null;
        SubscriptionMode mode = null;
        while (p.nextToken() != JsonToken.END_OBJECT) {
            String field = p.currentName();
            p.nextToken();
            switch (field) {
                case "cacheId" -> cacheId = readString(p);
                case "key" -> key = readString(p);
                case "mode" -> mode = readMode(p);
                default -> p.skipChildren();
            }
        }
        return new BidiSubscribe.CacheSelector(cacheId, key, mode);
    }

    private static SubscriptionMode readMode(JsonParser p) throws IOException {
        String name = readString(p);
        if (name == null) {
            return null;
        }
        try {
            return SubscriptionMode.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw new BidiProtocolException("Unknown subscription mode '" + name + "'", e);
        }
    }

    private static List<CacheOperationRequest> readOperations(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_ARRAY) {
            throw new BidiProtocolException("Expected 'operations' to be an array");
        }
        List<CacheOperationRequest> operations = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) {
            operations.add(readOperation(p));
        }
        return operations;
    }

    private static CacheOperationRequest readOperation(JsonParser p) throws IOException {
        if (p.currentToken() != JsonToken.START_OBJECT) {
            throw new BidiProtocolException("Expected a bulk operation object");
        }
        BulkOperationType operationType = null;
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
                    if (name != null) {
                        try {
                            operationType = BulkOperationType.valueOf(name);
                        } catch (IllegalArgumentException e) {
                            throw new BidiProtocolException("Unknown bulk operationType '" + name + "'", e);
                        }
                    }
                }
                case "ttl" -> ttl = readLong(p);
                case "counterValue" -> counterValue = readLong(p);
                case "requestId" -> requestId = readString(p);
                case "cacheId" -> cacheId = readString(p);
                case "key" -> key = readString(p);
                case "value" -> value = readString(p);
                default -> p.skipChildren();
            }
        }
        return new CacheOperationRequest(operationType, ttl, counterValue, requestId, cacheId, key, value);
    }

    /**
     * Read a scalar string field value the parser is positioned on: {@code null} for a JSON null, otherwise
     * the value's text (a number/boolean is coerced to text, as databinding would); a structured
     * object/array is rejected.
     */
    private static String readString(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new BidiProtocolException("Expected a scalar value");
        }
        return p.getValueAsString();
    }

    /** Read a primitive {@code long} field value: a JSON null yields 0; a structured value is rejected. */
    private static long readLong(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return 0L;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new BidiProtocolException("Expected a numeric value");
        }
        return p.getValueAsLong();
    }

    /** Read a primitive {@code boolean} field value: a JSON null yields {@code false}. */
    private static boolean readBoolean(JsonParser p) throws IOException {
        JsonToken token = p.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return false;
        }
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            throw new BidiProtocolException("Expected a boolean value");
        }
        return p.getValueAsBoolean();
    }
}
