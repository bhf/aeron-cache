package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;
import com.dslplatform.json.StringConverter;
import com.dslplatform.json.runtime.Settings;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A dsl-json implementation of the streaming codec, for an allocation A/B against the hand-rolled
 * streaming-Jackson {@link JacksonStreamCodec}. It is byte-for-byte identical on the wire (pinned by the codec
 * parity tests); only the allocation profile differs.
 *
 * <p><b>Cache-update frame.</b> The hot {@link CacheUpdateEvent} is written by hand here because its opaque
 * {@code itemValue} rides as its native JSON type (string or number); this mirrors {@link CacheUpdateEventEncoder}'s
 * hand-written streaming path byte-for-byte (fields in record order, explicit nulls, the event type as its enum
 * name). A value type that path does not reproduce exactly falls back to the shared Jackson mapper, identical to
 * the Jackson encoder's own fallback.</p>
 *
 * <p><b>Ack frame.</b> The cold {@link SubscriptionAck} is written by dsl-json's {@code @CompiledJson} generated
 * writer, resolved by naming convention from the shared {@link DslJson}; a default {@code DslJson} emits it
 * byte-identically to databinding (explicit nulls, record field order).</p>
 *
 * <p>Thread-safety: the {@link DslJson} and the generated converters are safe for concurrent use; the per-thread
 * writer isolates the mutable scratch state across the agent and request threads that push frames. The streaming
 * edges only ever push (no inbound JSON), so unlike the bidi codec there is no reader or decode flyweight here.</p>
 */
public final class DslJsonStreamCodec implements StreamCodec {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    // A frame whose encoded size exceeds this drops its grown writer, bounding per-thread retention after a
    // one-off large frame - mirroring the Jackson encoder's reused-builder cap so the memory behaviour matches too.
    private static final int MAX_REUSED_WRITER_BYTES = 64 * 1024;

    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);

    private static final byte[] NAME_CACHE_ID = {'"', 'c', 'a', 'c', 'h', 'e', 'I', 'd', '"', ':'};
    private static final byte[] NAME_EVENT_TYPE = {',', '"', 'e', 'v', 'e', 'n', 't', 'T', 'y', 'p', 'e', '"', ':'};
    private static final byte[] NAME_ITEM_KEY = {',', '"', 'i', 't', 'e', 'm', 'K', 'e', 'y', '"', ':'};
    private static final byte[] NAME_ITEM_VALUE = {',', '"', 'i', 't', 'e', 'm', 'V', 'a', 'l', 'u', 'e', '"', ':'};
    private static final byte[] NAME_REQUEST_ID = {',', '"', 'r', 'e', 'q', 'u', 'e', 's', 't', 'I', 'd', '"', ':'};

    /** The shared Jackson mapper, for a cache-update value the hand-written path does not reproduce exactly. */
    private final ObjectMapper fallback = new ObjectMapper();

    @Override
    public byte[] encode(CacheUpdateEvent<?> event) {
        if (!CacheUpdateEventEncoder.isStreamableValue(event.itemValue())) {
            try {
                return fallback.writeValueAsBytes(event);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not encode cache update event", e);
            }
        }
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        writeEvent(writer, event);
        return finish(writer);
    }

    @Override
    public byte[] encode(SubscriptionAck ack) {
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        try {
            DSL.serialize(writer, ack);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode subscription ack", e);
        }
        return finish(writer);
    }

    private static byte[] finish(JsonWriter writer) {
        final byte[] bytes = writer.toByteArray();
        if (bytes.length > MAX_REUSED_WRITER_BYTES) {
            WRITERS.remove();
        }
        return bytes;
    }

    /**
     * Hand-write a cache-update event, matching {@link CacheUpdateEventEncoder} / databinding byte-for-byte:
     * fields in record order, explicit nulls, the event type as its enum name, and the opaque value with its
     * native JSON type.
     */
    private static void writeEvent(JsonWriter writer, CacheUpdateEvent<?> e) {
        writer.writeByte((byte) '{');
        writer.writeAscii(NAME_CACHE_ID);
        writeString(writer, e.cacheId());
        writer.writeAscii(NAME_EVENT_TYPE);
        if (e.eventType() == null) {
            writer.writeNull();
        } else {
            writer.writeString(e.eventType().name());
        }
        writer.writeAscii(NAME_ITEM_KEY);
        writeString(writer, e.itemKey());
        writer.writeAscii(NAME_ITEM_VALUE);
        writeValue(writer, e.itemValue());
        writer.writeAscii(NAME_REQUEST_ID);
        writeString(writer, e.requestId());
        writer.writeByte((byte) '}');
    }

    private static void writeString(JsonWriter writer, String value) {
        if (value == null) {
            writer.writeNull();
        } else {
            StringConverter.serialize(value, writer);
        }
    }

    /**
     * Write the opaque item value with the same bytes databinding produces for the admitted runtime types: a
     * JSON string for a {@code String}, a bare JSON number for a boxed {@code Long}/{@code Integer}, or null.
     */
    private static void writeValue(JsonWriter writer, Object value) {
        switch (value) {
            case null -> writer.writeNull();
            case String s -> StringConverter.serialize(s, writer);
            case Long l -> NumberConverter.serialize(l.longValue(), writer);
            case Integer i -> NumberConverter.serialize(i.intValue(), writer);
            default -> throw new IllegalStateException(
                    "Not a streamable value type: " + value.getClass().getName());
        }
    }
}
