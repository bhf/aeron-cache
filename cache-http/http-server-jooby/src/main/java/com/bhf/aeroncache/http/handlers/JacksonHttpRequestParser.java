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
 * The HTTP gateway's original request parser: the hand-rolled streaming-Jackson path. A thin instance adapter
 * over the static {@link HttpRequestParsers}, so the long-standing parser is the baseline arm of the dsl-json
 * A/B without being rewritten - {@link DslJsonHttpRequestParser} is behaviourally identical to it.
 */
public final class JacksonHttpRequestParser implements HttpRequestParser {

    @Override
    public PutItemRequest parsePutItem(InputStream body) throws IOException {
        return HttpRequestParsers.parsePutItem(body);
    }

    @Override
    public PutTimedItemRequest parsePutTimedItem(InputStream body) throws IOException {
        return HttpRequestParsers.parsePutTimedItem(body);
    }

    @Override
    public PatchItemRequest parsePatchItem(InputStream body) throws IOException {
        return HttpRequestParsers.parsePatchItem(body);
    }

    @Override
    public PutCounterRequest parsePutCounter(InputStream body) throws IOException {
        return HttpRequestParsers.parsePutCounter(body);
    }

    @Override
    public PutTimedCounterRequest parsePutTimedCounter(InputStream body) throws IOException {
        return HttpRequestParsers.parsePutTimedCounter(body);
    }

    @Override
    public IncrementCounterRequest parseIncrementCounter(InputStream body) throws IOException {
        return HttpRequestParsers.parseIncrementCounter(body);
    }

    @Override
    public DecrementCounterRequest parseDecrementCounter(InputStream body) throws IOException {
        return HttpRequestParsers.parseDecrementCounter(body);
    }

    @Override
    public SetCounterRequest parseSetCounter(InputStream body) throws IOException {
        return HttpRequestParsers.parseSetCounter(body);
    }

    @Override
    public BulkCacheOpsRequest parseBulkCacheOps(InputStream body) throws IOException {
        return HttpRequestParsers.parseBulkCacheOps(body);
    }
}
