package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.requests.DecrementCounterRequest;
import com.bhf.aeroncache.http.requests.IncrementCounterRequest;
import com.bhf.aeroncache.http.requests.PatchItemRequest;
import com.bhf.aeroncache.http.requests.PutCounterRequest;
import com.bhf.aeroncache.http.requests.PutItemRequest;
import com.bhf.aeroncache.http.requests.PutTimedCounterRequest;
import com.bhf.aeroncache.http.requests.PutTimedItemRequest;
import com.bhf.aeroncache.http.requests.SetCounterRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;

import java.io.IOException;
import java.io.InputStream;

/**
 * The deserialization seam for the HTTP gateway's fixed-schema inbound request bodies, mirroring
 * {@link com.bhf.aeroncache.http.encoding.HttpResponseWriter} on the encode side, so the JSON implementation
 * can be swapped without touching the route handlers.
 *
 * <p>Two implementations are selected via {@code HTTP_JSON_IMPL} (see
 * {@link com.bhf.aeroncache.http.encoding.HttpJsonCodecs}): {@link JacksonHttpRequestParser} (delegating to
 * {@link HttpRequestParsers}) and the dsl-json {@link DslJsonHttpRequestParser}. Both are behaviourally
 * identical, including rejecting an unknown field or a structured value where a scalar is expected with an
 * {@link IOException}, which the handlers map to a 400.
 */
public interface HttpRequestParser {

    PutItemRequest parsePutItem(InputStream body) throws IOException;

    PutTimedItemRequest parsePutTimedItem(InputStream body) throws IOException;

    PatchItemRequest parsePatchItem(InputStream body) throws IOException;

    PutCounterRequest parsePutCounter(InputStream body) throws IOException;

    PutTimedCounterRequest parsePutTimedCounter(InputStream body) throws IOException;

    IncrementCounterRequest parseIncrementCounter(InputStream body) throws IOException;

    DecrementCounterRequest parseDecrementCounter(InputStream body) throws IOException;

    SetCounterRequest parseSetCounter(InputStream body) throws IOException;

    BulkCacheOpsRequest parseBulkCacheOps(InputStream body) throws IOException;
}
