package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.models.Reusable;
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.runtime.Settings;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A dsl-json implementation of the streaming codec, for an allocation A/B against {@link JacksonStreamCodec}.
 * Byte-for-byte identical on the wire (pinned by the codec parity tests); only allocation differs.
 *
 * <p>The hot {@link CacheUpdateEvent} is written by hand because its opaque {@code itemValue} rides as its
 * native JSON type, mirroring {@link CacheUpdateEventEncoder}; value types it cannot reproduce exactly fall back
 * to the shared Jackson mapper. The cold {@link SubscriptionAck} uses dsl-json's generated {@code @CompiledJson}
 * writer.
 *
 * <p>Thread-safe: the {@link DslJson} is shared and a per-thread writer isolates scratch state. The streaming
 * edges only push, so there is no reader or decode flyweight. A writer grown by an oversized frame is dropped
 * rather than reused, bounding per-thread retention.
 */
public final class DslJsonStreamCodec implements StreamCodec {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    private static final int MAX_REUSED_WRITER_BYTES = 64 * 1024;

    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);

    private static final byte[] NAME_CACHE_ID = {'"', 'c', 'a', 'c', 'h', 'e', 'I', 'd', '"', ':'};
    private static final byte[] NAME_EVENT_TYPE = {',', '"', 'e', 'v', 'e', 'n', 't', 'T', 'y', 'p', 'e', '"', ':'};
    private static final byte[] NAME_ITEM_KEY = {',', '"', 'i', 't', 'e', 'm', 'K', 'e', 'y', '"', ':'};
    private static final byte[] NAME_ITEM_VALUE = {',', '"', 'i', 't', 'e', 'm', 'V', 'a', 'l', 'u', 'e', '"', ':'};
    private static final byte[] NAME_REQUEST_ID = {',', '"', 'r', 'e', 'q', 'u', 'e', 's', 't', 'I', 'd', '"', ':'};

    private final ObjectMapper fallback = new ObjectMapper();

    @Override
    public byte[] encode(CacheUpdateEvent<?> event) {
        if (!CacheUpdateEventEncoder.isStreamableValue(event.itemValue())) {
            return databind(event);
        }
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        writeEvent(writer, event.cacheId(), event.eventType(), event.itemKey(), event.itemValue(), event.requestId());
        return finish(writer);
    }

    @Override
    public byte[] encode(StreamingUpdate update) {
        final Object value = update.rawItemValue();
        if (!(value instanceof Reusable) && !CacheUpdateEventEncoder.isStreamableValue(value)) {
            return databind(update.toEvent());
        }
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        writeEvent(writer, update.rawCacheId(), update.eventType(), update.rawItemKey(), value,
                update.rawRequestId());
        return finish(writer);
    }

    private byte[] databind(CacheUpdateEvent<?> event) {
        try {
            return fallback.writeValueAsBytes(event);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode cache update event", e);
        }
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
    private static void writeEvent(JsonWriter writer, Object cacheId, CacheUpdateEvent.EventType eventType,
                                   Object itemKey, Object itemValue, Object requestId) {
        writer.writeByte((byte) '{');
        writer.writeAscii(NAME_CACHE_ID);
        JsonText.writeText(writer, cacheId);
        writer.writeAscii(NAME_EVENT_TYPE);
        if (eventType == null) {
            writer.writeNull();
        } else {
            writer.writeString(eventType.name());
        }
        writer.writeAscii(NAME_ITEM_KEY);
        JsonText.writeText(writer, itemKey);
        writer.writeAscii(NAME_ITEM_VALUE);
        JsonText.writeValue(writer, itemValue);
        writer.writeAscii(NAME_REQUEST_ID);
        JsonText.writeText(writer, requestId);
        writer.writeByte((byte) '}');
    }
}
