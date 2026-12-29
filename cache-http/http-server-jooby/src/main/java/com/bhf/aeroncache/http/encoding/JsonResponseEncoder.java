package com.bhf.aeroncache.http.encoding;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jooby.Context;
import io.jooby.MediaType;
import io.jooby.MessageEncoder;
import io.jooby.output.BufferedOutput;
import io.jooby.output.Output;
import io.jooby.output.OutputFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * JSON response encoder for the HTTP gateway's hot, fixed-schema response records.
 *
 * <p>The mirror image of the request parsers: Jooby's {@code JacksonModule} encoder databinds every response,
 * allocating a fresh {@code DefaultSerializerProvider} (and the bean-serializer machinery behind it) per call,
 * which an allocation profile showed as the gateway's remaining Jackson cost once the read path was
 * de-databound. The per-request responses are a handful of flat records, so they are written straight into the
 * pooled output buffer by the selected {@link HttpResponseWriter} - either the hand-written streaming-Jackson
 * arm or the dsl-json arm of the {@code HTTP_JSON_IMPL} allocation A/B (see {@link HttpJsonCodecs}) - skipping
 * databinding entirely.</p>
 *
 * <p>Both arms produce byte-for-byte what {@code ObjectMapper.writeValueAsBytes} produced for these records
 * (field order, null fields and the enum-as-name status are preserved); the parity tests pin that. Any response
 * type the writer does not {@link HttpResponseWriter#handles handle} (lists, gateway info, stats, cluster-tools
 * and near-cache payloads) falls through to a databinding {@link ObjectMapper}, so its wire shape is unchanged.
 * Registered for {@code application/json} after the Jackson module, which it supersedes for output while the
 * module stays installed for its decoder.</p>
 */
public final class JsonResponseEncoder implements MessageEncoder {

    // A larger response drops its thread's buffer, so that one doesn't hold on to the memory for good
    private static final int MAX_REUSED_BUFFER_BYTES = 256 * 1024;
    private static final ThreadLocal<ByteArrayOutputStream> BUFFERS = ThreadLocal.withInitial(ByteArrayOutputStream::new);

    private final HttpResponseWriter writer;
    private final ObjectMapper fallback;

    public JsonResponseEncoder(HttpResponseWriter writer, ObjectMapper fallback) {
        this.writer = writer;
        this.fallback = fallback;
    }

    @Override
    public Output encode(Context ctx, Object value) throws Exception {
        ctx.setDefaultResponseType(MediaType.json);
        return encode(ctx.getOutputFactory(), value, writer, fallback);
    }

    /** Encoded in full before an output is taken, because nothing would release the output if the encoding failed. */
    private static Output databind(OutputFactory outputs, Object value, ObjectMapper mapper) throws IOException {
        ByteArrayOutputStream json = BUFFERS.get();
        json.reset();
        mapper.writeValue(json, value);
        BufferedOutput out = outputs.allocate();
        json.writeTo(out.asOutputStream());
        if (json.size() > MAX_REUSED_BUFFER_BYTES) {
            BUFFERS.remove();
        }
        return out;
    }

    /**
     * Encode a response to JSON. A hot, fixed-schema record is written straight into a buffer from the output
     * factory by the {@code writer} - no databinding; the buffer is returned for the send pipeline to flush and
     * release. Anything the writer does not handle is databound by the fallback mapper and wrapped. The
     * buffer-allocation and fallback gating stays here (shared by both arms); the writer only writes a type it
     * declares it handles. Package-visible and taking the {@link OutputFactory} and writer directly so the
     * parity tests can drive the real buffer path for each arm without a {@link Context}.
     */
    static Output encode(OutputFactory outputs, Object value, HttpResponseWriter writer, ObjectMapper fallback)
            throws IOException {
        if (!writer.handles(value)) {
            return databind(outputs, value, fallback);
        }
        BufferedOutput out = outputs.allocate();
        writer.write(out, value);
        return out;
    }
}
