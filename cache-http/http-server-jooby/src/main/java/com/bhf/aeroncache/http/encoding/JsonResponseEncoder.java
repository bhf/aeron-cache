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
 * Encodes the HTTP gateway's responses to JSON. Those built by {@link DslJsonHttpResponses} are JSON already. The
 * gateway's fixed-schema records are written by {@link JacksonHttpResponseWriter}, and anything else (lists, gateway
 * info, stats and cluster tools payloads) is databound.
 *
 * <p>Registered for {@code application/json} after Jooby's Jackson module, which it supersedes for output while the
 * module stays installed for its decoder.</p>
 */
public final class JsonResponseEncoder implements MessageEncoder {

    // A larger response drops its thread's buffer, so that one doesn't hold on to the memory for good
    private static final int MAX_REUSED_BUFFER_BYTES = 256 * 1024;
    private static final ThreadLocal<ByteArrayOutputStream> BUFFERS = ThreadLocal.withInitial(ByteArrayOutputStream::new);

    private final ObjectMapper fallback;

    public JsonResponseEncoder(ObjectMapper fallback) {
        this.fallback = fallback;
    }

    @Override
    public Output encode(Context ctx, Object value) throws Exception {
        ctx.setDefaultResponseType(MediaType.json);
        return encode(ctx.getOutputFactory(), value, fallback);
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

    /** Joined in the output's own buffer, which is normally the direct one that the socket is written from. */
    private static Output join(OutputFactory outputs, byte[][] pieces) {
        int size = 0;
        for (byte[] piece : pieces) {
            size += piece.length;
        }
        BufferedOutput out = outputs.allocate(size);
        for (byte[] piece : pieces) {
            out.write(piece);
        }
        return out;
    }

    /** Takes the {@link OutputFactory} directly so that tests can use the real buffers without a {@link Context}. */
    static Output encode(OutputFactory outputs, Object value, ObjectMapper fallback) throws IOException {
        final Object body = value instanceof HttpResponse response ? response.body() : value;
        if (body instanceof byte[] json) {
            return outputs.wrap(json);
        }
        if (body instanceof byte[][] pieces) {
            return join(outputs, pieces);
        }
        if (!JacksonHttpResponseWriter.isKnown(body)) {
            return databind(outputs, body, fallback);
        }
        BufferedOutput out = outputs.allocate();
        JacksonHttpResponseWriter.write(out, body);
        return out;
    }
}
