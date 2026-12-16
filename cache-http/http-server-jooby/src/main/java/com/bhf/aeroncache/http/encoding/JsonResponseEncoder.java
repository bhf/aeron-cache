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
import com.fasterxml.jackson.core.util.ByteArrayBuilder;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jooby.Context;
import io.jooby.MediaType;
import io.jooby.MessageEncoder;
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

    private static final JsonFactory GEN_FACTORY = JsonFactory.builder()
            .recyclerPool(JsonRecyclerPools.newLockFreePool())
            .build();

    private final ObjectMapper fallback;

    public JsonResponseEncoder(ObjectMapper fallback) {
        this.fallback = fallback;
    }

    @Override
    public Output encode(Context ctx, Object value) throws Exception {
        ctx.setDefaultResponseType(MediaType.json);
        OutputFactory outputs = ctx.getOutputFactory();
        byte[] streamed = toJsonBytes(value);
        return outputs.wrap(streamed != null ? streamed : fallback.writeValueAsBytes(value));
    }

    /**
     * Serialise a known hot response record to UTF-8 JSON bytes, or return {@code null} when the value is
     * not one this encoder handles (the caller then falls back to databinding). Package-visible for the
     * parity test.
     */
    static byte[] toJsonBytes(Object value) throws IOException {
        ByteArrayBuilder bytes = new ByteArrayBuilder();
        try (JsonGenerator gen = GEN_FACTORY.createGenerator(bytes, JsonEncoding.UTF8)) {
            if (!writeKnown(gen, value)) {
                return null;
            }
        }
        return bytes.toByteArray();
    }

    private static boolean writeKnown(JsonGenerator g, Object value) throws IOException {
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
            default -> {
                return false;
            }
        }
        return true;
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
