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
 * The deserialization seam for the HTTP gateway's fixed-schema inbound request bodies, so the JSON
 * implementation that parses them can be swapped without touching the route handlers - the decode half of the
 * HTTP gateway's dsl-json A/B, and the mirror of {@link com.bhf.aeroncache.http.encoding.HttpResponseWriter}
 * on the encode side.
 *
 * <p>Two implementations exist, selected together with the response writer by the {@code HTTP_JSON_IMPL}
 * gateway environment variable (default {@code dsljson}) via
 * {@link com.bhf.aeroncache.http.encoding.HttpJsonCodecs}: the hand-rolled streaming-Jackson path
 * ({@link JacksonHttpRequestParser}, delegating to the existing {@link HttpRequestParsers}) the gateway has
 * always used, and a dsl-json path ({@link DslJsonHttpRequestParser}) built for the same allocation A/B the
 * bidi gateway runs on its inbound frames.</p>
 *
 * <p>Both arms are behaviourally identical on every well-formed and realistic body (pinned against databinding
 * by the parser parity tests): same records, same field-order tolerance, and - matching the databind default
 * they replace - the same rejection of an unknown field or of a structured value where a scalar is expected,
 * thrown as an {@link IOException} so the handlers' {@code catch} maps a bad body to a 400 (the HTTP contract
 * tests assert this). Only the allocation profile differs between runs.</p>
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
