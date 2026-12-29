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
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteFeature;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import io.jooby.output.BufferedOutput;

import java.io.IOException;

/**
 * Writes the gateway's hot, fixed-schema response records to a streaming {@link JsonGenerator} over the pooled output
 * buffer, byte-for-byte as {@code ObjectMapper.writeValueAsBytes} would but without the cost of databinding.
 *
 * <p>The generator comes from one {@link JsonFactory} with the same lock-free {@link JsonRecyclerPools} pool
 * the request parsers use, so its encoding buffers are recycled across the Jooby worker threads.</p>
 */
final class JacksonHttpResponseWriter {

    // AUTO_CLOSE_TARGET is disabled so closing the generator flushes its bytes into the output buffer
    // without closing the buffer's stream (which the Jooby send pipeline still owns).
    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();

    private JacksonHttpResponseWriter() {
    }

    /** Whether {@link #write} can write this type. */
    static boolean isKnown(Object v) {
        return v instanceof GetItemResponse
                || v instanceof GetCacheHashResponse
                || v instanceof PutItemResponse
                || v instanceof PatchItemResponse
                || v instanceof DeleteItemResponse
                || v instanceof CancelItemRemovalResponse
                || v instanceof CreateCacheResponse
                || v instanceof DeleteCacheResponse
                || v instanceof ClearCacheResponse
                || v instanceof GetCounterResponse
                || v instanceof IncrementCounterResponse
                || v instanceof DecrementCounterResponse
                || v instanceof SetCounterResponse
                || v instanceof RequestErrorResponse;
    }

    static void write(BufferedOutput out, Object value) throws IOException {
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(out.asOutputStream(), JsonEncoding.UTF8)) {
            writeKnown(gen, value);
        }
    }

    private static void writeKnown(JsonGenerator g, Object value) throws IOException {
        switch (value) {
            case GetItemResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                str(g, "value", r.value());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case PutItemResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case PatchItemResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case DeleteItemResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case CancelItemRemovalResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case CreateCacheResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case DeleteCacheResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case ClearCacheResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case GetCounterResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                lng(g, "value", r.value());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case IncrementCounterResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                lng(g, "value", r.value());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case DecrementCounterResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                lng(g, "value", r.value());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case SetCounterResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                str(g, "key", r.key());
                lng(g, "value", r.value());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            case GetCacheHashResponse r -> {
                g.writeStartObject();
                str(g, "cacheId", r.cacheId());
                status(g, r.operationStatus());
                g.writeNumberField("hash", r.hash());
                g.writeEndObject();
            }
            case RequestErrorResponse r -> {
                g.writeStartObject();
                str(g, "errorMsg", r.errorMsg());
                str(g, "helpMsg", r.helpMsg());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            default -> throw new IllegalStateException(
                    "Not a known response type: " + value.getClass().getName());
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

    /** Write a boxed-long field, or {@code "name":null} when the value is null. */
    private static void lng(JsonGenerator g, String name, Long value) throws IOException {
        if (value == null) {
            g.writeNullField(name);
        } else {
            g.writeNumberField(name, value.longValue());
        }
    }

    /** Write the operationStatus field as the enum constant name, matching Jackson's default enum output. */
    private static void status(JsonGenerator g, CacheOperationStatus status) throws IOException {
        if (status == null) {
            g.writeNullField("operationStatus");
        } else {
            g.writeStringField("operationStatus", status.name());
        }
    }
}
