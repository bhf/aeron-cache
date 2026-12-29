package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.encoding.JsonBulkRequest;
import com.bhf.aeroncache.encoding.JsonText;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulk;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulkResponse;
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
import com.dslplatform.json.runtime.Settings;

import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * A dsl-json implementation of the bidi websocket codec, for an allocation A/B against the streaming-Jackson
 * {@code JacksonBidiCodec}. Byte-for-byte identical on the wire (pinned by the codec parity tests).
 *
 * <p><b>Encode.</b> Flat server frames use dsl-json's generated {@code @CompiledJson} writers, whose default
 * output (explicit nulls, enum {@code name()}, record field order) matches databinding. The hottest frame,
 * {@link BidiStreamUpdate}, is written by hand because its opaque {@code value} rides as its native JSON type,
 * mirroring {@code WsJsonEncoder}. Frames built from a cache's results are also written by hand, straight from
 * the decoded fields.
 *
 * <p><b>Decode.</b> Inbound frames bind onto a per-thread {@link BidiInboundFrame} flyweight, so decode
 * allocates only the resulting record and its strings. Bulk operations are left as views over the frame, except in
 * unusually written frames, which decode via the shared Jackson codec.
 *
 * <p>Thread-safe: the {@link DslJson} is shared; the reader, writer and flyweight are per-thread. A writer
 * grown by an oversized frame is dropped rather than reused, bounding per-thread retention.
 */
public final class DslJsonBidiCodec implements BidiCodec {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    @SuppressWarnings("unchecked")
    private static final JsonReader.BindObject<BidiInboundFrame> FRAME_BINDER =
            (JsonReader.BindObject<BidiInboundFrame>) DSL.tryFindBinder(BidiInboundFrame.class);

    private static final int MAX_REUSED_WRITER_BYTES = 64 * 1024;

    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);
    private static final ThreadLocal<JsonReader<Object>> READERS =
            ThreadLocal.withInitial(() -> DSL.newReader(new byte[0]));
    private static final ThreadLocal<BidiInboundFrame> FRAMES = ThreadLocal.withInitial(BidiInboundFrame::new);

    private static final byte[] TYPE = ascii("{\"type\":\"");
    private static final byte[] CORRELATION_ID = ascii("\",\"correlationId\":");
    private static final byte[] EVENT_TYPE = ascii(",\"eventType\":");
    private static final byte[] STATUS = ascii(",\"status\":");
    private static final byte[] CACHE_ID = ascii(",\"cacheId\":");
    private static final byte[] KEY = ascii(",\"key\":");
    private static final byte[] VALUE = ascii(",\"value\":");
    private static final byte[] ITEMS = ascii(",\"items\":{");
    private static final byte[] STATS = ascii(",\"stats\":[");
    private static final byte[] TIMERS = ascii(",\"timers\":[");
    private static final byte[] OPERATION_RESPONSES = ascii(",\"operationResponses\":[");
    private static final byte[] END_OF_BATCH = ascii(",\"endOfBatch\":");
    private static final byte[] HASH = ascii(",\"hash\":");
    private static final byte[] FIRST_REQUEST_ID = ascii("{\"requestId\":");
    private static final byte[] FIRST_CACHE_ID = ascii("{\"cacheId\":");
    private static final byte[] FIRST_TIMER_TYPE = ascii("{\"timerType\":");
    private static final byte[] DEADLINE = ascii(",\"deadline\":");
    private static final byte[] ADDED_COUNT = ascii(",\"addedCount\":");
    private static final byte[] REMOVED_COUNT = ascii(",\"removedCount\":");
    private static final byte[] CLEARED_COUNT = ascii(",\"clearedCount\":");
    private static final byte[] SIZE = ascii(",\"size\":");
    private static final byte[] TRUE = ascii("true");
    private static final byte[] FALSE = ascii("false");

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
            case BidiClientMessage.BULK -> {
                final JsonBulkRequest bulk = JsonBulkRequest.parseFrame(raw);
                yield bulk == null ? jacksonFallback.parse(raw) : new BidiBulk(frame.correlationId, bulk.operations());
            }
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
        if (message instanceof BidiBulkResponse) {
            return jacksonFallback.write(message).getBytes(StandardCharsets.UTF_8);
        }
        final JsonWriter writer = newFrame();
        try {
            if (message instanceof BidiStreamUpdate update) {
                writeStreamUpdate(writer, update.correlationId(), update.eventType(), update.cacheId(), update.key(),
                        update.value());
            } else {
                DSL.serialize(writer, message);
            }
        } catch (Exception e) {
            throw new BidiProtocolException("Could not encode " + message.type() + " frame", e);
        }
        return finish(writer);
    }

    @Override
    public byte[] encodeCommandResponse(String correlationId, CacheOperationStatus status, Object cacheId, Object key,
                                        Object value) {
        final JsonWriter writer = newFrame();
        startFrame(writer, BidiServerMessage.COMMAND_RESPONSE, correlationId);
        writeName(writer, STATUS, orNone(status));
        writeText(writer, CACHE_ID, cacheId);
        writeText(writer, KEY, key);
        writeText(writer, VALUE, value);
        writer.writeByte(JsonWriter.OBJECT_END);
        return finish(writer);
    }

    @Override
    public byte[] encodeStreamUpdate(StreamingUpdate update) {
        final JsonWriter writer = newFrame();
        writeStreamUpdate(writer, update.rawRequestId(), update.eventType(), update.rawCacheId(), update.rawItemKey(),
                update.rawItemValue());
        return finish(writer);
    }

    @Override
    public byte[] encodeEntries(String correlationId, CacheOperationStatus status, Object cacheId,
                                Consumer<BiConsumer<Object, Object>> entries, boolean endOfBatch, long hash) {
        final JsonWriter writer = newFrame();
        startFrame(writer, BidiServerMessage.ENTRIES, correlationId);
        writeName(writer, STATUS, orNone(status));
        writeText(writer, CACHE_ID, cacheId);
        writer.writeAscii(ITEMS);
        final int start = writer.size();
        entries.accept((key, value) -> {
            separate(writer, start);
            JsonText.writeText(writer, key);
            writer.writeByte(JsonWriter.SEMI);
            JsonText.writeText(writer, value);
        });
        writer.writeByte(JsonWriter.OBJECT_END);
        writeEndOfBatch(writer, endOfBatch);
        writeNumber(writer, HASH, hash);
        writer.writeByte(JsonWriter.OBJECT_END);
        return finish(writer);
    }

    @Override
    public byte[] encodeStats(String correlationId, CacheStatsResult<?> result) {
        final JsonWriter writer = newFrame();
        startFrame(writer, BidiServerMessage.STATS, correlationId);
        writeName(writer, STATUS, orNone(result.getOperationStatus()));
        writer.writeAscii(STATS);
        final int start = writer.size();
        for (CacheStats<?> stat : result.getStats()) {
            separate(writer, start);
            writeText(writer, FIRST_CACHE_ID, stat.getCacheId());
            writeNumber(writer, ADDED_COUNT, stat.addedCount);
            writeNumber(writer, REMOVED_COUNT, stat.removedCount);
            writeNumber(writer, CLEARED_COUNT, stat.clearedCount);
            writeNumber(writer, SIZE, stat.size);
            writer.writeByte(JsonWriter.OBJECT_END);
        }
        return finishList(writer, true);
    }

    @Override
    public byte[] encodeTimers(String correlationId, AllTimersResult<?, ?> result) {
        final JsonWriter writer = newFrame();
        startFrame(writer, BidiServerMessage.TIMERS, correlationId);
        writeName(writer, STATUS, orNone(result.getOperationStatus()));
        writer.writeAscii(TIMERS);
        final int start = writer.size();
        for (TimerDetails<?, ?> timer : result.getTimers()) {
            separate(writer, start);
            writeName(writer, FIRST_TIMER_TYPE, timer.timerType);
            writeText(writer, CACHE_ID, timer.getCacheId());
            writeText(writer, KEY, timer.getKey());
            writeNumber(writer, DEADLINE, timer.deadline);
            writer.writeByte(JsonWriter.OBJECT_END);
        }
        return finishList(writer, result.isEndOfBatch());
    }

    @Override
    public byte[] encodeBulkResponse(String correlationId, BulkCacheOpsResult<?, ?, ?> result) {
        final JsonWriter writer = newFrame();
        startFrame(writer, BidiServerMessage.BULK_RESPONSE, correlationId);
        writer.writeAscii(OPERATION_RESPONSES);
        final int start = writer.size();
        for (CacheOperationResultDetails<?, ?, ?> details : result.getOperations()) {
            separate(writer, start);
            writeText(writer, FIRST_REQUEST_ID, details.requestId());
            writeName(writer, STATUS, details.getOperationStatus());
            writeText(writer, CACHE_ID, details.getCacheId());
            writeText(writer, KEY, details.getKey());
            writeText(writer, VALUE, details.getValue());
            writer.writeByte(JsonWriter.OBJECT_END);
        }
        return finishList(writer, result.isEndOfBatch());
    }

    /**
     * Hand-write a stream update, matching {@code WsJsonEncoder} / databinding byte-for-byte: fields in record
     * order, explicit nulls, the event type as its enum name, and the opaque value with its native JSON type.
     */
    private static void writeStreamUpdate(JsonWriter writer, Object correlationId, CacheUpdateEvent.EventType eventType,
                                          Object cacheId, Object key, Object value) {
        startFrame(writer, BidiServerMessage.STREAM_UPDATE, correlationId);
        writeName(writer, EVENT_TYPE, eventType);
        writeText(writer, CACHE_ID, cacheId);
        writeText(writer, KEY, key);
        writer.writeAscii(VALUE);
        JsonText.writeValue(writer, value);
        writer.writeByte(JsonWriter.OBJECT_END);
    }

    private static JsonWriter newFrame() {
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        return writer;
    }

    private static byte[] finish(JsonWriter writer) {
        final byte[] bytes = writer.toByteArray();
        if (bytes.length > MAX_REUSED_WRITER_BYTES) {
            WRITERS.remove();
        }
        return bytes;
    }

    private static byte[] finishList(JsonWriter writer, boolean endOfBatch) {
        writer.writeByte(JsonWriter.ARRAY_END);
        writeEndOfBatch(writer, endOfBatch);
        writer.writeByte(JsonWriter.OBJECT_END);
        return finish(writer);
    }

    private static void startFrame(JsonWriter writer, String type, Object correlationId) {
        writer.writeAscii(TYPE);
        writer.writeAscii(type);
        writeText(writer, CORRELATION_ID, correlationId);
    }

    /** Write a comma, unless this is the first element since {@code start}. */
    private static void separate(JsonWriter writer, int start) {
        if (writer.size() > start) {
            writer.writeByte(JsonWriter.COMMA);
        }
    }

    private static void writeText(JsonWriter writer, byte[] field, Object text) {
        writer.writeAscii(field);
        JsonText.writeText(writer, text);
    }

    private static void writeNumber(JsonWriter writer, byte[] field, long number) {
        writer.writeAscii(field);
        NumberConverter.serialize(number, writer);
    }

    private static void writeName(JsonWriter writer, byte[] field, Enum<?> value) {
        writer.writeAscii(field);
        if (value == null) {
            writer.writeNull();
        } else {
            writer.writeString(value.name());
        }
    }

    private static void writeEndOfBatch(JsonWriter writer, boolean endOfBatch) {
        writer.writeAscii(END_OF_BATCH);
        writer.writeAscii(endOfBatch ? TRUE : FALSE);
    }

    private static CacheOperationStatus orNone(CacheOperationStatus status) {
        return status == null ? CacheOperationStatus.NONE : status;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
