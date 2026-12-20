package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.core.util.ByteArrayBuilder;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * Streaming JSON encoder for the hot {@link CacheUpdateEvent} frame pushed to every websocket and SSE
 * subscriber. The event is a handful of flat fields, so it is written straight to a streaming
 * {@link JsonGenerator}, skipping Jackson databinding (which allocates a serializer provider per event).
 * {@code WsJsonEncoder} delegates to {@link #write}; the SSE handlers call {@link #encode}.
 *
 * <p>Output is byte-for-byte what {@code ObjectMapper.writeValueAsBytes} produced; {@code
 * CacheUpdateEventEncoderTest} pins that. The opaque {@code itemValue} is streamed only for the types this
 * encoder reproduces exactly (string, boxed integer/long, null); any other type takes the databinding fallback.
 * The generator uses a shared {@link JsonRecyclerPools} pool so buffers are recycled across threads, and the
 * scratch builder is reused per thread but not retained after an oversized frame.
 */
public final class CacheUpdateEventEncoder {

    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();

    private static final int MAX_REUSED_BUILDER_BYTES = 64 * 1024;

    private static final ThreadLocal<ByteArrayBuilder> BUILDERS = ThreadLocal.withInitial(ByteArrayBuilder::new);

    private final ObjectMapper fallback;

    public CacheUpdateEventEncoder(ObjectMapper fallback) {
        this.fallback = fallback;
    }

    /**
     * Encode a cache update event to its JSON bytes. A streamable value is written straight through a
     * streaming generator with no databinding; anything else is databound by the fallback mapper,
     * byte-identical to Jackson.
     *
     * @param event the event to encode.
     * @return the UTF-8 JSON bytes to send on the stream.
     * @throws IOException if encoding fails.
     */
    public byte[] encode(CacheUpdateEvent<?> event) throws IOException {
        if (!isStreamableValue(event.itemValue())) {
            return fallback.writeValueAsBytes(event);
        }
        return streamFields(event.cacheId(), event.eventType(), event.itemKey(), event.itemValue(), event.requestId());
    }

    /**
     * Encode a {@link StreamingUpdate} to its JSON bytes, byte-for-byte as {@link #encode(CacheUpdateEvent)}
     * would for the same fields. The hot path streams the flyweight's fields straight through, with no event
     * allocated; only the cold databinding fallback (a value type the hand-written path cannot reproduce)
     * materialises a {@link CacheUpdateEvent}.
     *
     * @param update the update to encode.
     * @return the UTF-8 JSON bytes to send on the stream.
     * @throws IOException if encoding fails.
     */
    public byte[] encode(StreamingUpdate update) throws IOException {
        if (!isStreamableValue(update.itemValue())) {
            return fallback.writeValueAsBytes(update.toEvent());
        }
        return streamFields(update.cacheId(), update.eventType(), update.itemKey(), update.itemValue(),
                update.requestId());
    }

    private byte[] streamFields(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey,
                                Object itemValue, String requestId) throws IOException {
        ByteArrayBuilder builder = BUILDERS.get();
        builder.reset();
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(builder, JsonEncoding.UTF8)) {
            write(gen, cacheId, eventType, itemKey, itemValue, requestId);
        }
        byte[] bytes = builder.toByteArray();
        if (bytes.length > MAX_REUSED_BUILDER_BYTES) {
            BUILDERS.remove();
        }
        return bytes;
    }

    /**
     * The opaque {@code itemValue} types this encoder writes with the same bytes Jackson databinding would:
     * a string, a JSON number for a boxed integer/long, or null. Any other type must take the databinding
     * fallback for parity to hold.
     *
     * @param value the opaque value.
     * @return whether {@link #write} reproduces this value exactly.
     */
    public static boolean isStreamableValue(Object value) {
        return value == null || value instanceof String || value instanceof Long || value instanceof Integer;
    }

    /**
     * Write a cache update event straight to the generator, byte-for-byte as databinding would. The caller
     * owns the generator (so the websocket encoder can share its own pooled generator across frame types)
     * and must have checked {@link #isStreamableValue} on the event's {@code itemValue} first.
     *
     * @param g the generator to write to.
     * @param e the event to write.
     * @throws IOException if writing fails.
     */
    public static void write(JsonGenerator g, CacheUpdateEvent<?> e) throws IOException {
        write(g, e.cacheId(), e.eventType(), e.itemKey(), e.itemValue(), e.requestId());
    }

    /**
     * Write a cache update's fields straight to the generator, byte-for-byte as databinding would. Shared by the
     * {@link CacheUpdateEvent} and {@link StreamingUpdate} encode paths so both stay identical on the wire; the
     * caller owns the generator and must have checked {@link #isStreamableValue} on {@code itemValue} first.
     */
    public static void write(JsonGenerator g, String cacheId, CacheUpdateEvent.EventType eventType, String itemKey,
                             Object itemValue, String requestId) throws IOException {
        g.writeStartObject();
        str(g, "cacheId", cacheId);
        enumName(g, "eventType", eventType);
        str(g, "itemKey", itemKey);
        val(g, "itemValue", itemValue);
        str(g, "requestId", requestId);
        g.writeEndObject();
    }

    /** Write a string field, or {@code "name":null} when the value is null, as databinding would. */
    private static void str(JsonGenerator g, String name, String value) throws IOException {
        if (value == null) {
            g.writeNullField(name);
        } else {
            g.writeStringField(name, value);
        }
    }

    /**
     * Write the opaque value field with the same bytes databinding produces for the types
     * {@link #isStreamableValue} admits: a string, a JSON number for a boxed integer/long, or {@code null}.
     */
    private static void val(JsonGenerator g, String name, Object value) throws IOException {
        if (value == null) {
            g.writeNullField(name);
        } else if (value instanceof String s) {
            g.writeStringField(name, s);
        } else if (value instanceof Long l) {
            g.writeNumberField(name, l.longValue());
        } else if (value instanceof Integer i) {
            g.writeNumberField(name, i.intValue());
        } else {
            throw new IllegalStateException("Not a streamable value type: " + value.getClass().getName());
        }
    }

    /** Write an enum field as its constant name (Jackson's default), or {@code "name":null}. */
    private static void enumName(JsonGenerator g, String name, Enum<?> value) throws IOException {
        if (value == null) {
            g.writeNullField(name);
        } else {
            g.writeStringField(name, value.name());
        }
    }
}
