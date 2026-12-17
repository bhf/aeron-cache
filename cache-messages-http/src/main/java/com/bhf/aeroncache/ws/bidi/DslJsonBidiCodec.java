package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommand;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribe;
import com.bhf.aeroncache.ws.bidi.messages.BidiUnsubscribe;
import com.bhf.aeroncache.ws.bidi.messages.WsOp;
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonReader;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;
import com.dslplatform.json.StringConverter;
import com.dslplatform.json.runtime.Settings;

import java.nio.charset.StandardCharsets;

/**
 * A dsl-json implementation of the bidi websocket codec, for an allocation A/B against the hand-rolled
 * streaming-Jackson {@code JacksonBidiCodec}. It is byte-for-byte identical on the wire (pinned by the codec
 * parity tests); only the allocation profile differs.
 *
 * <p><b>Encode.</b> The flat server frames are written by dsl-json's {@code @CompiledJson} generated writers,
 * resolved by naming convention from the shared {@link DslJson}. The output is byte-identical to Jackson for
 * free: a default {@code DslJson} takes the generated "always serialize" path, which emits explicit
 * {@code "field":null}, enum constants by {@code name()} and fields in record-declaration order - exactly what
 * databinding produced. The hottest frame, {@link BidiStreamUpdate}, is written by hand here because its opaque
 * {@code value} rides as its native JSON type (string or number); this mirrors {@code WsJsonEncoder}'s
 * hand-written streaming path for the same frame, keeping the comparison fair on the one frame that dominates.
 * The batched bulk response carries an external request type and is off the profiled path, so it falls back to
 * the shared Jackson codec, byte-identical to the Jackson encoder's own fallback.</p>
 *
 * <p><b>Decode.</b> Inbound frames bind onto a per-thread {@link BidiInboundFrame} flyweight (see its javadoc),
 * so decode allocates only the resulting sealed record and its field strings - the same shape the streaming
 * codec allocates. Bulk frames decode via the shared Jackson codec, which binds their external operation type.</p>
 *
 * <p>Thread-safety: the {@link DslJson} and the generated converters are safe for concurrent use; the per-thread
 * reader, writer and flyweight isolate the mutable scratch state across the agent and request threads.</p>
 */
public final class DslJsonBidiCodec implements BidiCodec {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    @SuppressWarnings("unchecked")
    private static final JsonReader.BindObject<BidiInboundFrame> FRAME_BINDER =
            (JsonReader.BindObject<BidiInboundFrame>) DSL.tryFindBinder(BidiInboundFrame.class);

    // A frame whose encoded size exceeds this drops its grown writer, bounding per-thread retention after a
    // one-off large frame - mirroring WsJsonEncoder's reused-builder cap so the memory behaviour matches too.
    private static final int MAX_REUSED_WRITER_BYTES = 64 * 1024;

    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);
    private static final ThreadLocal<JsonReader<Object>> READERS =
            ThreadLocal.withInitial(() -> DSL.newReader(new byte[0]));
    private static final ThreadLocal<BidiInboundFrame> FRAMES = ThreadLocal.withInitial(BidiInboundFrame::new);

    private static final byte[] NAME_TYPE = {'"', 't', 'y', 'p', 'e', '"', ':'};
    private static final byte[] NAME_CORRELATION_ID = {',', '"', 'c', 'o', 'r', 'r', 'e', 'l', 'a', 't', 'i', 'o', 'n', 'I', 'd', '"', ':'};
    private static final byte[] NAME_EVENT_TYPE = {',', '"', 'e', 'v', 'e', 'n', 't', 'T', 'y', 'p', 'e', '"', ':'};
    private static final byte[] NAME_CACHE_ID = {',', '"', 'c', 'a', 'c', 'h', 'e', 'I', 'd', '"', ':'};
    private static final byte[] NAME_KEY = {',', '"', 'k', 'e', 'y', '"', ':'};
    private static final byte[] NAME_VALUE = {',', '"', 'v', 'a', 'l', 'u', 'e', '"', ':'};

    /** The shared Jackson codec, for the cold bulk frames whose external types dsl-json would otherwise bind. */
    private final BidiMessageCodec jacksonFallback = new BidiMessageCodec();

    @Override
    public BidiClientMessage parse(byte[] json) {
        final BidiInboundFrame frame = FRAMES.get();
        frame.reset();
        try {
            final JsonReader<Object> reader = READERS.get().process(json, json.length);
            reader.getNextToken();
            FRAME_BINDER.bind(reader, frame);
        } catch (BidiProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new BidiProtocolException("Malformed JSON frame", e);
        }
        return toMessage(frame, json);
    }

    @Override
    public BidiClientMessage parse(String json) {
        return parse(json.getBytes(StandardCharsets.UTF_8));
    }

    private BidiClientMessage toMessage(BidiInboundFrame frame, byte[] raw) {
        final String type = frame.type;
        if (type == null) {
            throw new BidiProtocolException("Frame missing 'type' field");
        }
        return switch (type) {
            case BidiClientMessage.COMMAND -> new BidiCommand(frame.correlationId, parseOp(frame.op),
                    frame.cacheId, frame.key, frame.value, frame.ttl, frame.counterValue);
            case BidiClientMessage.SUBSCRIBE -> new BidiSubscribe(frame.correlationId, frame.counters,
                    frame.sendSnapshot, frame.caches);
            case BidiClientMessage.UNSUBSCRIBE -> new BidiUnsubscribe(frame.correlationId, frame.counters,
                    frame.cacheId);
            // Bulk carries an external operation type and is off the profiled path: decode it with Jackson.
            case BidiClientMessage.BULK -> jacksonFallback.parse(raw);
            default -> throw new BidiProtocolException("Unknown frame type '" + type + "'");
        };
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

    @Override
    public byte[] encode(BidiServerMessage message) {
        // The bulk response's external type is not compiled; keep it byte-identical via the Jackson codec.
        if (message instanceof com.bhf.aeroncache.ws.bidi.messages.BidiBulkResponse) {
            return jacksonFallback.write(message).getBytes(StandardCharsets.UTF_8);
        }
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        try {
            if (message instanceof BidiStreamUpdate update) {
                writeStreamUpdate(writer, update);
            } else {
                DSL.serialize(writer, message);
            }
        } catch (Exception e) {
            throw new BidiProtocolException("Could not encode " + message.type() + " frame", e);
        }
        final byte[] bytes = writer.toByteArray();
        if (bytes.length > MAX_REUSED_WRITER_BYTES) {
            WRITERS.remove();
        }
        return bytes;
    }

    /**
     * Hand-write a stream update, matching {@code WsJsonEncoder} / databinding byte-for-byte: fields in record
     * order, explicit nulls, the event type as its enum name, and the opaque value with its native JSON type.
     */
    private static void writeStreamUpdate(JsonWriter writer, BidiStreamUpdate u) {
        writer.writeByte((byte) '{');
        writer.writeAscii(NAME_TYPE);
        writeString(writer, u.type());
        writer.writeAscii(NAME_CORRELATION_ID);
        writeString(writer, u.correlationId());
        writer.writeAscii(NAME_EVENT_TYPE);
        if (u.eventType() == null) {
            writer.writeNull();
        } else {
            writer.writeString(u.eventType().name());
        }
        writer.writeAscii(NAME_CACHE_ID);
        writeString(writer, u.cacheId());
        writer.writeAscii(NAME_KEY);
        writeString(writer, u.key());
        writer.writeAscii(NAME_VALUE);
        writeValue(writer, u.value());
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
     * Write the opaque update value with the same bytes databinding produces for the admitted runtime types: a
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
