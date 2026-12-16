package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.core.util.ByteArrayBuilder;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * Streaming JSON encoder for the hot {@link CacheUpdateEvent} frame pushed to every streaming subscriber.
 *
 * <p>The shared heart of the websocket and SSE gateways' streamed-update path: both push the same
 * {@link CacheUpdateEvent}, and both paid for it through Jackson databinding (a fresh
 * {@code DefaultSerializerProvider} and the bean-serializer machinery per event). The event is a handful of
 * flat fields, so it is written straight to a streaming {@link JsonGenerator} here, skipping databinding
 * while keeping Jackson's UTF-8 generator and escaping. The websocket encoder ({@code WsJsonEncoder})
 * delegates its {@code CacheUpdateEvent} case to {@link #write}; the SSE route handlers call {@link #encode}
 * in place of the {@code ObjectWriter} they used before.</p>
 *
 * <p>Output is byte-for-byte what {@code ObjectMapper.writeValueAsBytes} produced for the event - field
 * order, null fields and the enum-as-name {@code eventType} are preserved; {@code CacheUpdateEventEncoderTest}
 * pins that. The event's {@code itemValue} is opaque: only the value types this encoder reproduces exactly
 * (a string, a boxed integer/long, or null) are streamed; any other runtime value type takes the databinding
 * fallback so parity always holds. The generator comes from one {@link JsonFactory} with the same lock-free
 * {@link JsonRecyclerPools} pool the HTTP gateway's encoder uses, so its encoding buffers are recycled across
 * the agent and request threads that send frames.</p>
 */
public final class CacheUpdateEventEncoder {

    // AUTO_CLOSE_TARGET is disabled so closing the generator flushes its bytes into the builder without
    // closing the builder (which this class still owns and reads from).
    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();

    // A frame whose encoded size exceeds this leaves its grown buffer out of the reused builder, bounding
    // per-thread retention after a one-off large value (streamed values run up to the websocket frame limit);
    // typical frames are far smaller and keep reusing one builder.
    private static final int MAX_REUSED_BUILDER_BYTES = 64 * 1024;

    // The generator's own encoding buffers are already pooled, so the ByteArrayBuilder was the last per-frame
    // allocation on this path. It is reused per sending thread rather than reallocated each call - thread-local
    // because the encoder is one shared instance called from the agent and request threads. toByteArray() still
    // returns a fresh copy, so the returned bytes (handed to Netty, which does not own their release) are
    // unaffected; the builder is only scratch.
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
        ByteArrayBuilder builder = BUILDERS.get();
        builder.reset();
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(builder, JsonEncoding.UTF8)) {
            write(gen, event);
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
        g.writeStartObject();
        str(g, "cacheId", e.cacheId());
        enumName(g, "eventType", e.eventType());
        str(g, "itemKey", e.itemKey());
        val(g, "itemValue", e.itemValue());
        str(g, "requestId", e.requestId());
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
