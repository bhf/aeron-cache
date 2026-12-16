package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CancelItemRemovalResponse;
import com.bhf.aeroncache.http.responses.ClearCacheResponse;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.DecrementCounterResponse;
import com.bhf.aeroncache.http.responses.DeleteCacheResponse;
import com.bhf.aeroncache.http.responses.DeleteItemResponse;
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
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jooby.Context;
import io.jooby.MediaType;
import io.jooby.MessageEncoder;
import io.jooby.output.BufferedOutput;
import io.jooby.output.Output;
import io.jooby.output.OutputFactory;

import java.io.IOException;

/**
 * JSON response encoder for the HTTP gateway's hot, fixed-schema response records.
 *
 * <p>The mirror image of {@link com.bhf.aeroncache.http.handlers.HttpRequestParsers}: Jooby's
 * {@code JacksonModule} encoder databinds every response, allocating a fresh
 * {@code DefaultSerializerProvider} (and the bean-serializer machinery behind it) per call, which an
 * allocation profile showed as the gateway's remaining Jackson cost once the read path was de-databound.
 * The per-request responses are a handful of flat records, so they are written straight to a streaming
 * {@link JsonGenerator} here, skipping databinding while keeping Jackson's UTF-8 generator and escaping.</p>
 *
 * <p>The generator comes from one {@link JsonFactory} with the same lock-free {@link JsonRecyclerPools}
 * pool the request parsers use, so its encoding buffers are recycled across the Jooby worker threads.
 * Output is byte-for-byte what {@code ObjectMapper.writeValueAsBytes} produced for these records (field
 * order, null fields and the enum-as-name status are preserved); {@code HttpRequestParsersTest}'s sibling
 * {@code JsonResponseEncoderTest} pins that. Any response type not handled here (lists, gateway info,
 * stats, cluster-tools and near-cache payloads) falls through to a databinding {@link ObjectMapper}, so
 * its wire shape is unchanged. Registered for {@code application/json} after the Jackson module, which it
 * supersedes for output while the module stays installed for its decoder.</p>
 */
public final class JsonResponseEncoder implements MessageEncoder {

    // AUTO_CLOSE_TARGET is disabled so closing the generator flushes its bytes into the output buffer
    // without closing the buffer's stream (which the Jooby send pipeline still owns).
    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();

    private final ObjectMapper fallback;

    public JsonResponseEncoder(ObjectMapper fallback) {
        this.fallback = fallback;
    }

    @Override
    public Output encode(Context ctx, Object value) throws Exception {
        ctx.setDefaultResponseType(MediaType.json);
        return encode(ctx.getOutputFactory(), value, fallback);
    }

    /**
     * Encode a response to JSON. A hot, fixed-schema record is written straight into a buffer from the
     * output factory via a streaming generator - no intermediate byte[] and no databinding; the buffer is
     * returned for the send pipeline to flush and release. Anything else is databound by the fallback
     * mapper and wrapped. Package-visible and taking the {@link OutputFactory} directly so the parity test
     * can drive the real buffer path without a {@link Context}.
     */
    static Output encode(OutputFactory outputs, Object value, ObjectMapper fallback) throws IOException {
        if (!isStreamable(value)) {
            return outputs.wrap(fallback.writeValueAsBytes(value));
        }
        BufferedOutput out = outputs.allocate();
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(out.asOutputStream(), JsonEncoding.UTF8)) {
            writeKnown(gen, value);
        }
        return out;
    }

    /**
     * Whether {@link #writeKnown} handles this type. Gates the buffer allocation so an unhandled type never
     * allocates (and would then have to leak or release) a pooled output buffer - it takes the wrap path
     * instead. Kept in step with {@link #writeKnown} by the parity test, which covers every type here.
     */
    private static boolean isStreamable(Object v) {
        return v instanceof GetItemResponse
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
            case RequestErrorResponse r -> {
                g.writeStartObject();
                str(g, "errorMsg", r.errorMsg());
                str(g, "helpMsg", r.helpMsg());
                status(g, r.operationStatus());
                g.writeEndObject();
            }
            default -> throw new IllegalStateException(
                    "Not a streamable response type: " + value.getClass().getName());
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
