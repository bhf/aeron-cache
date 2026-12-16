package com.bhf.aeroncache.ws.encoding;

import com.bhf.aeroncache.encoding.CacheUpdateEventEncoder;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommandResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiError;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.core.util.ByteArrayBuilder;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * JSON encoder for the websocket gateway's hot, fixed-schema streaming frames.
 *
 * <p>The websocket counterpart of the HTTP gateway's {@code JsonResponseEncoder}, applying the same lesson:
 * Jackson databinding allocates a fresh {@code DefaultSerializerProvider} (and the bean-serializer machinery
 * behind it) per call, which an allocation profile showed as the HTTP gateway's remaining Jackson cost once
 * the read path was de-databound. The gateway's hottest websocket frames - the streaming cache update pushed
 * to every subscriber ({@link CacheUpdateEvent} on the one-directional routes, {@link BidiStreamUpdate} on
 * the bidi route) plus the per-command {@link BidiCommandResponse} and {@link BidiError} - are a handful of
 * flat records, so they are written straight to a streaming {@link JsonGenerator} here, skipping databinding
 * while keeping Jackson's UTF-8 generator and escaping.</p>
 *
 * <p>The generator comes from one {@link JsonFactory} with the default {@link JsonRecyclerPools} pool, so its
 * encoding buffers are recycled across the agent and request threads that send frames. Output is byte-for-byte
 * what {@code ObjectMapper.writeValueAsBytes} (and the shared {@code BidiMessageCodec}) produced for these
 * records - field order, null fields and the enum-as-name discriminators are preserved; {@code WsJsonEncoderTest}
 * pins that. Any frame not handled here (the once-per-subscription acks and the batched entries/stats/timers/bulk
 * frames, which carry collections) falls through to a databinding {@link ObjectMapper}, so its wire shape is
 * unchanged - mirroring the HTTP encoder, which also streams only the flat hot records and databinds the rest.</p>
 *
 * <p>Unlike the HTTP encoder this returns a {@code byte[]} rather than a pooled Jooby {@code Output}: the HTTP
 * Context send pipeline owns the buffer and releases it after the flush, whereas the websocket send path wraps
 * whatever buffer it is handed into a Netty {@code ByteBuf} without taking over its release, so a pooled output
 * buffer could be recycled while a frame is still in flight. The per-frame {@code byte[]} is the same single
 * allocation {@code writeValueAsBytes} makes; the databinding it replaces is what the profile charged for.</p>
 */
public final class WsJsonEncoder {

    // AUTO_CLOSE_TARGET is disabled so closing the generator flushes its bytes into the builder without
    // closing the builder (which this class still owns and reads from).
    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.defaultPool())
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();

    // A frame whose encoded size exceeds this leaves its grown buffer out of the reused builder, bounding
    // per-thread retention after a one-off large frame (values run up to the websocket frame limit); typical
    // frames are far smaller and keep reusing one builder.
    private static final int MAX_REUSED_BUILDER_BYTES = 64 * 1024;

    // The generator's own encoding buffers are already pooled, so the ByteArrayBuilder was the last per-frame
    // allocation on this path. It is reused per sending thread rather than reallocated each call - thread-local
    // because the encoder is one shared instance called from the agent and request threads. toByteArray() still
    // returns a fresh copy, so the returned bytes (which the websocket send path wraps into a Netty ByteBuf
    // without owning their release) are unaffected; the builder is only scratch.
    private static final ThreadLocal<ByteArrayBuilder> BUILDERS = ThreadLocal.withInitial(ByteArrayBuilder::new);

    private final ObjectMapper fallback;

    public WsJsonEncoder(ObjectMapper fallback) {
        this.fallback = fallback;
    }

    /**
     * Encode a websocket frame to its JSON bytes. A hot, fixed-schema record is written straight through a
     * streaming generator with no databinding; anything else is databound by the fallback mapper, byte-identical
     * to Jackson.
     *
     * @param value the frame to encode.
     * @return the UTF-8 JSON bytes to send on the websocket.
     * @throws IOException if encoding fails.
     */
    public byte[] encode(Object value) throws IOException {
        if (!isStreamable(value)) {
            return fallback.writeValueAsBytes(value);
        }
        ByteArrayBuilder builder = BUILDERS.get();
        builder.reset();
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(builder, JsonEncoding.UTF8)) {
            writeKnown(gen, value);
        }
        byte[] bytes = builder.toByteArray();
        if (bytes.length > MAX_REUSED_BUILDER_BYTES) {
            BUILDERS.remove();
        }
        return bytes;
    }

    /**
     * Whether {@link #writeKnown} handles this frame. The frames carrying an opaque value ({@link CacheUpdateEvent}
     * and {@link BidiStreamUpdate}) are only streamed when that value is a type this encoder reproduces exactly
     * (a string, a boxed integer/long, or null); anything else takes the databinding fallback so parity holds for
     * every runtime value type. Kept in step with {@link #writeKnown} by the parity test.
     */
    private static boolean isStreamable(Object value) {
        return switch (value) {
            case CacheUpdateEvent<?> event -> CacheUpdateEventEncoder.isStreamableValue(event.itemValue());
            case BidiStreamUpdate update -> CacheUpdateEventEncoder.isStreamableValue(update.value());
            case BidiCommandResponse ignored -> true;
            case BidiError ignored -> true;
            case null, default -> false;
        };
    }

    private static void writeKnown(JsonGenerator g, Object value) throws IOException {
        switch (value) {
            case CacheUpdateEvent<?> e -> CacheUpdateEventEncoder.write(g, e);
            case BidiStreamUpdate u -> {
                g.writeStartObject();
                str(g, "type", u.type());
                str(g, "correlationId", u.correlationId());
                enumName(g, "eventType", u.eventType());
                str(g, "cacheId", u.cacheId());
                str(g, "key", u.key());
                val(g, "value", u.value());
                g.writeEndObject();
            }
            case BidiCommandResponse r -> {
                g.writeStartObject();
                str(g, "type", r.type());
                str(g, "correlationId", r.correlationId());
                status(g, r.status());
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                str(g, "value", r.value());
                g.writeEndObject();
            }
            case BidiError er -> {
                g.writeStartObject();
                str(g, "type", er.type());
                str(g, "correlationId", er.correlationId());
                status(g, er.status());
                str(g, "message", er.message());
                g.writeEndObject();
            }
            default -> throw new IllegalStateException(
                    "Not a streamable frame type: " + value.getClass().getName());
        }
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
     * Write an opaque value field with the same bytes databinding produces for the types {@link #isStreamableValue}
     * admits: a string, a JSON number for a boxed integer/long, or {@code null}.
     */
    private static void val(JsonGenerator g, String name, Object value) throws IOException {
        switch (value) {
            case null -> g.writeNullField(name);
            case String s -> g.writeStringField(name, s);
            case Long l -> g.writeNumberField(name, l.longValue());
            case Integer i -> g.writeNumberField(name, i.intValue());
            default -> throw new IllegalStateException(
                    "Not a streamable value type: " + value.getClass().getName());
        }
    }

    /** Write the status field as the enum constant name, matching Jackson's default enum output. */
    private static void status(JsonGenerator g, CacheOperationStatus status) throws IOException {
        enumName(g, "status", status);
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
