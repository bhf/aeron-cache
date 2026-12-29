package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.encoding.JsonText;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Writes results straight to JSON, with no Strings for the ids, keys and values that are held as bytes. */
public final class DslJsonHttpResponses implements HttpResponses {

    // A larger response drops its thread's writer, so that one doesn't hold on to the memory for good
    private static final int MAX_REUSED_WRITER_BYTES = 1024 * 1024;
    private static final DslJson<Object> DSL = new DslJson<>();
    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);

    private static final byte[] FIRST_CACHE_ID = ascii("{\"cacheId\":");
    private static final byte[] FIRST_KEY = ascii("{\"key\":");
    private static final byte[] FIRST_REQUEST_ID = ascii("{\"requestId\":");
    private static final byte[] FIRST_OPERATION_STATUS = ascii("{\"operationStatus\":");
    private static final byte[] FIRST_TIMER_TYPE = ascii("{\"timerType\":");
    private static final byte[] CACHE_ID = ascii(",\"cacheId\":");
    private static final byte[] KEY = ascii(",\"key\":");
    private static final byte[] VALUE = ascii(",\"value\":");
    private static final byte[] OPERATION_STATUS = ascii(",\"operationStatus\":");
    private static final byte[] STATUS = ascii(",\"status\":");
    private static final byte[] DEADLINE = ascii(",\"deadline\":");
    private static final byte[] HASH = ascii(",\"hash\":");
    private static final byte[] ITEMS = ascii(",\"items\":[");
    private static final byte[] TIMERS = ascii(",\"timers\":[");
    private static final byte[] OPERATION_RESPONSES = ascii(",\"operationResponses\":[");

    @Override
    public HttpResponse cache(Object cacheId, CacheOperationStatus status) {
        final JsonWriter writer = newWriter();
        writeText(writer, FIRST_CACHE_ID, cacheId);
        writeName(writer, OPERATION_STATUS, status);
        return finish(writer, status);
    }

    @Override
    public HttpResponse item(Object cacheId, Object key, CacheOperationStatus status) {
        final JsonWriter writer = newWriter();
        writeText(writer, FIRST_CACHE_ID, cacheId);
        writeText(writer, KEY, key);
        writeName(writer, OPERATION_STATUS, status);
        return finish(writer, status);
    }

    @Override
    public HttpResponse item(Object cacheId, Object key, Object value, CacheOperationStatus status) {
        final JsonWriter writer = newWriter();
        writeText(writer, FIRST_CACHE_ID, cacheId);
        writeText(writer, KEY, key);
        writer.writeAscii(VALUE);
        JsonText.writeValue(writer, value);
        writeName(writer, OPERATION_STATUS, status);
        return finish(writer, status);
    }

    @Override
    public HttpResponse hash(Object cacheId, CacheOperationStatus status, long hash) {
        final JsonWriter writer = newWriter();
        writeText(writer, FIRST_CACHE_ID, cacheId);
        writeName(writer, OPERATION_STATUS, status);
        writeNumber(writer, HASH, hash);
        return finish(writer, status);
    }

    @Override
    public HttpResponse entries(Object cacheId, CacheOperationStatus status,
                                Consumer<BiConsumer<Object, Object>> entries, long hash) {
        final JsonWriter writer = newWriter();
        startEntries(writer, cacheId, status);
        writeEntries(writer, entries);
        return finishEntries(writer, status, hash);
    }

    @Override
    public Batches<GetAllCacheEntriesResult<?, ?, ?>> entries() {
        return new ListBatches<>() {
            @Override
            boolean isLast(GetAllCacheEntriesResult<?, ?, ?> batch) {
                return batch.isEndOfBatch();
            }

            @Override
            void start(JsonWriter writer, GetAllCacheEntriesResult<?, ?, ?> last) {
                startEntries(writer, last.getCacheId(), last.getStatus());
            }

            @Override
            void writeElements(JsonWriter writer, GetAllCacheEntriesResult<?, ?, ?> batch) {
                final Map<?, ?> values = batch.getValues();
                writeEntries(writer, values::forEach);
            }

            @Override
            HttpResponse finish(JsonWriter writer, GetAllCacheEntriesResult<?, ?, ?> last) {
                return finishEntries(writer, last.getStatus(), last.getHash());
            }
        };
    }

    @Override
    public Batches<AllTimersResult<?, ?>> timers() {
        return new ListBatches<>() {
            @Override
            boolean isLast(AllTimersResult<?, ?> batch) {
                return batch.isEndOfBatch();
            }

            @Override
            void start(JsonWriter writer, AllTimersResult<?, ?> last) {
                writeName(writer, FIRST_OPERATION_STATUS, last.getOperationStatus());
                writer.writeAscii(TIMERS);
            }

            @Override
            void writeElements(JsonWriter writer, AllTimersResult<?, ?> batch) {
                for (TimerDetails<?, ?> timer : batch.getTimers()) {
                    separate(writer);
                    writeName(writer, FIRST_TIMER_TYPE, timer.timerType);
                    writeText(writer, CACHE_ID, timer.getCacheId());
                    writeText(writer, KEY, timer.getKey());
                    writeNumber(writer, DEADLINE, timer.deadline);
                    writer.writeByte(JsonWriter.OBJECT_END);
                }
            }

            @Override
            HttpResponse finish(JsonWriter writer, AllTimersResult<?, ?> last) {
                writer.writeByte(JsonWriter.ARRAY_END);
                return DslJsonHttpResponses.finish(writer, last.getOperationStatus());
            }
        };
    }

    @Override
    public Batches<BulkCacheOpsResult<?, ?, ?>> bulk(String requestId) {
        return new ListBatches<>() {
            @Override
            boolean isLast(BulkCacheOpsResult<?, ?, ?> batch) {
                return batch.isEndOfBatch();
            }

            @Override
            void start(JsonWriter writer, BulkCacheOpsResult<?, ?, ?> last) {
                writeText(writer, FIRST_REQUEST_ID, requestId);
                writer.writeAscii(OPERATION_RESPONSES);
            }

            @Override
            void writeElements(JsonWriter writer, BulkCacheOpsResult<?, ?, ?> batch) {
                for (CacheOperationResultDetails<?, ?, ?> operation : batch.getOperations()) {
                    separate(writer);
                    writeText(writer, FIRST_REQUEST_ID, operation.requestId());
                    writeName(writer, STATUS, operation.getOperationStatus());
                    writeText(writer, CACHE_ID, operation.getCacheId());
                    writeText(writer, KEY, operation.getKey());
                    writeText(writer, VALUE, operation.getValue());
                    writer.writeByte(JsonWriter.OBJECT_END);
                }
            }

            @Override
            HttpResponse finish(JsonWriter writer, BulkCacheOpsResult<?, ?, ?> last) {
                writer.writeByte(JsonWriter.ARRAY_END);
                return DslJsonHttpResponses.finish(writer, CacheOperationStatus.SUCCESS);
            }
        };
    }

    /**
     * Writes a response whose list comes in batches. Each batch is taken from the writer as it arrives, because the
     * writer is shared with whatever other responses come in between. The pieces are left for the output to join.
     */
    private abstract static class ListBatches<R> implements Batches<R> {

        private List<byte[]> earlierElements = List.of();

        abstract boolean isLast(R batch);

        /** Write everything before the list's elements. */
        abstract void start(JsonWriter writer, R last);

        /** Write a batch's elements, with a comma between them. */
        abstract void writeElements(JsonWriter writer, R batch);

        /** Write everything after the list's elements. */
        abstract HttpResponse finish(JsonWriter writer, R last);

        @Override
        public final HttpResponse add(R batch) {
            final JsonWriter writer = newWriter();
            if (!isLast(batch)) {
                writeFollowingElements(writer, batch);
                if (writer.size() > 0) {
                    if (earlierElements.isEmpty()) {
                        earlierElements = new ArrayList<>();
                    }
                    earlierElements.add(take(writer));
                }
                return null;
            }
            start(writer, batch);
            if (earlierElements.isEmpty()) {
                writeElements(writer, batch);
                return finish(writer, batch);
            }
            final byte[] beginning = take(writer);
            final JsonWriter endWriter = newWriter();
            writeFollowingElements(endWriter, batch);
            final HttpResponse end = finish(endWriter, batch);
            return new HttpResponse(end.operationStatus(), join(beginning, (byte[]) end.body()));
        }

        /** Write a batch's elements to an empty writer, with a comma first if they follow an earlier batch's. */
        private void writeFollowingElements(JsonWriter writer, R batch) {
            if (earlierElements.isEmpty()) {
                writeElements(writer, batch);
                return;
            }
            writer.writeByte(JsonWriter.COMMA);
            writeElements(writer, batch);
            if (writer.size() == 1) {
                writer.reset();
            }
        }

        private byte[][] join(byte[] beginning, byte[] end) {
            final byte[][] pieces = new byte[earlierElements.size() + 2][];
            pieces[0] = beginning;
            for (int i = 0; i < earlierElements.size(); i++) {
                pieces[i + 1] = earlierElements.get(i);
            }
            pieces[pieces.length - 1] = end;
            return pieces;
        }
    }

    private static void startEntries(JsonWriter writer, Object cacheId, CacheOperationStatus status) {
        writeText(writer, FIRST_CACHE_ID, cacheId);
        writeName(writer, OPERATION_STATUS, status);
        writer.writeAscii(ITEMS);
    }

    private static void writeEntries(JsonWriter writer, Consumer<BiConsumer<Object, Object>> entries) {
        entries.accept((key, value) -> {
            separate(writer);
            writeText(writer, FIRST_KEY, key);
            writer.writeAscii(VALUE);
            JsonText.writeValue(writer, value);
            writer.writeByte(JsonWriter.OBJECT_END);
        });
    }

    private static HttpResponse finishEntries(JsonWriter writer, CacheOperationStatus status, long hash) {
        writer.writeByte(JsonWriter.ARRAY_END);
        writeNumber(writer, HASH, hash);
        return finish(writer, status);
    }

    private static JsonWriter newWriter() {
        final JsonWriter writer = WRITERS.get();
        writer.reset();
        return writer;
    }

    private static HttpResponse finish(JsonWriter writer, CacheOperationStatus status) {
        writer.writeByte(JsonWriter.OBJECT_END);
        return new HttpResponse(status, take(writer));
    }

    private static byte[] take(JsonWriter writer) {
        final byte[] json = writer.toByteArray();
        if (json.length > MAX_REUSED_WRITER_BYTES) {
            WRITERS.remove();
        }
        return json;
    }

    /** Write a comma if the last thing written was an element of the same list. */
    private static void separate(JsonWriter writer) {
        if (writer.size() > 0 && writer.getByteBuffer()[writer.size() - 1] == JsonWriter.OBJECT_END) {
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

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
