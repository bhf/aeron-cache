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
import io.jooby.output.BufferedOutput;

import java.io.IOException;

/**
 * The serialization seam for the HTTP gateway's hot, fixed-schema response records, so the JSON
 * implementation that writes them can be swapped without touching {@link JsonResponseEncoder} or the route
 * handlers - the HTTP sibling of the streaming gateways' {@code StreamCodec} and the bidi gateway's
 * {@code BidiCodec}.
 *
 * <p>Two implementations exist, selected by the {@code HTTP_JSON_IMPL} gateway environment variable (default
 * {@code dsljson}) via {@link HttpResponseWriters}: the hand-written streaming-Jackson path
 * ({@link JacksonHttpResponseWriter}) the gateway has always used, and a dsl-json path
 * ({@link DslJsonHttpResponseWriter}) built for the same allocation A/B the streaming and bidi gateways run.
 * Both write byte-for-byte identical JSON into the pooled Jooby output buffer (pinned against databinding by
 * the parity tests), so the only thing that varies between runs is the allocation profile - the point of the
 * comparison.</p>
 *
 * <p>Both arms cover exactly the response types in {@link #isKnown(Object)}; anything else is left to
 * {@link JsonResponseEncoder}'s databinding fallback, so its wire shape is unchanged.</p>
 */
public interface HttpResponseWriter {

    /**
     * Whether a writer handles this type. Both arms cover the same set, so the shared instanceof list lives
     * here and feeds the default {@link #handles(Object)}; it gates {@link JsonResponseEncoder}'s buffer
     * allocation so an unhandled type never allocates a pooled buffer. Kept in step with each arm's
     * {@code write} by the parity tests, which cover every type here.
     */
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

    /** Whether this writer can write {@code value}; the gateway databinds anything it cannot. */
    default boolean handles(Object value) {
        return isKnown(value);
    }

    /**
     * Write a known, fixed-schema response straight into the pooled output buffer, byte-for-byte as
     * {@code ObjectMapper.writeValueAsBytes} would (field names, field order, null fields and the
     * enum-as-name status). Called only for a {@code value} this writer {@link #handles(Object)}.
     */
    void write(BufferedOutput out, Object value) throws IOException;
}
