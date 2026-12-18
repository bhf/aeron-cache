package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CancelItemRemovalResponse;
import com.bhf.aeroncache.http.responses.ClearCacheResponse;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.DecrementCounterResponse;
import com.bhf.aeroncache.http.responses.DeleteCacheResponse;
import com.bhf.aeroncache.http.responses.DeleteItemResponse;
import com.bhf.aeroncache.http.responses.GetCacheHashResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetItemResponse;
import com.bhf.aeroncache.http.responses.IncrementCounterResponse;
import com.bhf.aeroncache.http.responses.PatchItemResponse;
import com.bhf.aeroncache.http.responses.PutItemResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.SetCounterResponse;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;
import com.dslplatform.json.StringConverter;
import com.dslplatform.json.runtime.Settings;
import io.jooby.output.BufferedOutput;

import java.io.IOException;

/**
 * A dsl-json implementation of the HTTP response writer, for an allocation A/B against the hand-written
 * streaming-Jackson {@link JacksonHttpResponseWriter}. It is byte-for-byte identical on the wire (pinned
 * against databinding by the parity tests); only the allocation profile differs.
 *
 * <p>Each flat response record is hand-written to a per-thread dsl-json {@link JsonWriter} and then flushed to
 * the pooled Jooby output buffer, mirroring the Jackson arm's streaming write into the same buffer so the two
 * arms differ only in their encoder allocations. Writing by hand (rather than via {@code @CompiledJson}
 * generated writers) keeps the response records annotation-free and reproduces databinding byte-for-byte:
 * fields in record order, explicit {@code "field":null}, and the operation status as its enum constant name.</p>
 *
 * <p>Thread-safety: the {@link DslJson} is safe for concurrent use; the per-thread writer isolates the mutable
 * scratch state across the Jooby worker threads that write responses.</p>
 */
public final class DslJsonHttpResponseWriter implements HttpResponseWriter {

    private static final DslJson<Object> DSL = new DslJson<>(Settings.withRuntime().includeServiceLoader());

    // A response whose encoded size exceeds this drops its grown writer, bounding per-thread retention after a
    // one-off large response (e.g. a large item value) - mirroring the streaming codecs' reused-buffer cap.
    private static final int MAX_REUSED_WRITER_BYTES = 64 * 1024;

    private static final ThreadLocal<JsonWriter> WRITERS = ThreadLocal.withInitial(DSL::newWriter);

    private static final byte[] OPEN_CACHE_ID = {'{', '"', 'c', 'a', 'c', 'h', 'e', 'I', 'd', '"', ':'};
    private static final byte[] OPEN_ERROR_MSG = {'{', '"', 'e', 'r', 'r', 'o', 'r', 'M', 's', 'g', '"', ':'};
    private static final byte[] COMMA_KEY = {',', '"', 'k', 'e', 'y', '"', ':'};
    private static final byte[] COMMA_VALUE = {',', '"', 'v', 'a', 'l', 'u', 'e', '"', ':'};
    private static final byte[] COMMA_HASH = {',', '"', 'h', 'a', 's', 'h', '"', ':'};
    private static final byte[] COMMA_HELP_MSG = {',', '"', 'h', 'e', 'l', 'p', 'M', 's', 'g', '"', ':'};
    private static final byte[] COMMA_STATUS =
            {',', '"', 'o', 'p', 'e', 'r', 'a', 't', 'i', 'o', 'n', 'S', 't', 'a', 't', 'u', 's', '"', ':'};

    @Override
    public void write(BufferedOutput out, Object value) throws IOException {
        JsonWriter writer = WRITERS.get();
        writer.reset();
        writeKnown(writer, value);
        writer.toStream(out.asOutputStream());
        if (writer.size() > MAX_REUSED_WRITER_BYTES) {
            WRITERS.remove();
        }
    }

    private static void writeKnown(JsonWriter w, Object value) {
        switch (value) {
            case GetItemResponse r -> {
                w.writeAscii(OPEN_CACHE_ID);
                str(w, r.cacheId());
                w.writeAscii(COMMA_KEY);
                str(w, r.key());
                w.writeAscii(COMMA_VALUE);
                str(w, r.value());
                status(w, r.operationStatus());
                w.writeByte((byte) '}');
            }
            case PutItemResponse r -> itemWrite(w, r.cacheId(), r.key(), r.operationStatus());
            case PatchItemResponse r -> itemWrite(w, r.cacheId(), r.key(), r.operationStatus());
            case DeleteItemResponse r -> itemWrite(w, r.cacheId(), r.key(), r.operationStatus());
            case CancelItemRemovalResponse r -> itemWrite(w, r.cacheId(), r.key(), r.operationStatus());
            case CreateCacheResponse r -> cacheLevel(w, r.cacheId(), r.operationStatus());
            case DeleteCacheResponse r -> cacheLevel(w, r.cacheId(), r.operationStatus());
            case ClearCacheResponse r -> cacheLevel(w, r.cacheId(), r.operationStatus());
            case GetCounterResponse r -> counter(w, r.cacheId(), r.key(), r.value(), r.operationStatus());
            case IncrementCounterResponse r -> counter(w, r.cacheId(), r.key(), r.value(), r.operationStatus());
            case DecrementCounterResponse r -> counter(w, r.cacheId(), r.key(), r.value(), r.operationStatus());
            case SetCounterResponse r -> counter(w, r.cacheId(), r.key(), r.value(), r.operationStatus());
            case GetCacheHashResponse r -> {
                w.writeAscii(OPEN_CACHE_ID);
                str(w, r.cacheId());
                status(w, r.operationStatus());
                w.writeAscii(COMMA_HASH);
                NumberConverter.serialize(r.hash(), w);
                w.writeByte((byte) '}');
            }
            case RequestErrorResponse r -> {
                w.writeAscii(OPEN_ERROR_MSG);
                str(w, r.errorMsg());
                w.writeAscii(COMMA_HELP_MSG);
                str(w, r.helpMsg());
                status(w, r.operationStatus());
                w.writeByte((byte) '}');
            }
            default -> throw new IllegalStateException(
                    "Not a known response type: " + value.getClass().getName());
        }
    }

    private static void itemWrite(JsonWriter w, String cacheId, String key, CacheOperationStatus status) {
        w.writeAscii(OPEN_CACHE_ID);
        str(w, cacheId);
        w.writeAscii(COMMA_KEY);
        str(w, key);
        status(w, status);
        w.writeByte((byte) '}');
    }

    private static void cacheLevel(JsonWriter w, String cacheId, CacheOperationStatus status) {
        w.writeAscii(OPEN_CACHE_ID);
        str(w, cacheId);
        status(w, status);
        w.writeByte((byte) '}');
    }

    private static void counter(JsonWriter w, String cacheId, String key, Long value, CacheOperationStatus status) {
        w.writeAscii(OPEN_CACHE_ID);
        str(w, cacheId);
        w.writeAscii(COMMA_KEY);
        str(w, key);
        w.writeAscii(COMMA_VALUE);
        lng(w, value);
        status(w, status);
        w.writeByte((byte) '}');
    }

    /** Write a string field value, or {@code null}, as databinding would. */
    private static void str(JsonWriter w, String value) {
        if (value == null) {
            w.writeNull();
        } else {
            StringConverter.serialize(value, w);
        }
    }

    /** Write a boxed-long field value, or {@code null}. */
    private static void lng(JsonWriter w, Long value) {
        if (value == null) {
            w.writeNull();
        } else {
            NumberConverter.serialize(value.longValue(), w);
        }
    }

    /** Write the operationStatus field (name and value) as the enum constant name, matching Jackson. */
    private static void status(JsonWriter w, CacheOperationStatus status) {
        w.writeAscii(COMMA_STATUS);
        if (status == null) {
            w.writeNull();
        } else {
            w.writeString(status.name());
        }
    }
}
