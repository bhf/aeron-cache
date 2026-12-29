package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.responses.CacheItem;
import com.bhf.aeroncache.http.responses.CounterItem;
import com.bhf.aeroncache.http.responses.CreateCacheResponse;
import com.bhf.aeroncache.http.responses.GetCacheHashResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetItemResponse;
import com.bhf.aeroncache.http.responses.GetTimersResponse;
import com.bhf.aeroncache.http.responses.PutItemResponse;
import com.bhf.aeroncache.http.responses.TimerInfo;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.responses.BulkCacheOpsResponse;
import com.bhf.aeroncache.models.bulk.responses.CacheOperationResponse;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.bhf.aeroncache.encoding.JsonText.textOf;

/** Copies results into records, which {@link JsonResponseEncoder} later writes with Jackson. */
public final class JacksonHttpResponses implements HttpResponses {

    @Override
    public HttpResponse cache(Object cacheId, CacheOperationStatus status) {
        return new HttpResponse(status, new CreateCacheResponse(textOf(cacheId), status));
    }

    @Override
    public HttpResponse item(Object cacheId, Object key, CacheOperationStatus status) {
        return new HttpResponse(status, new PutItemResponse(textOf(cacheId), textOf(key), status));
    }

    @Override
    public HttpResponse item(Object cacheId, Object key, Object value, CacheOperationStatus status) {
        return new HttpResponse(status, isCounter(value)
                ? new GetCounterResponse(textOf(cacheId), textOf(key), counterOf(value), status)
                : new GetItemResponse(textOf(cacheId), textOf(key), textOf(value), status));
    }

    @Override
    public HttpResponse hash(Object cacheId, CacheOperationStatus status, long hash) {
        return new HttpResponse(status, new GetCacheHashResponse(textOf(cacheId), status, hash));
    }

    @Override
    public HttpResponse entries(Object cacheId, CacheOperationStatus status,
                                Consumer<BiConsumer<Object, Object>> entries, long hash) {
        final List<Object> items = new ArrayList<>();
        entries.accept((key, value) -> items.add(itemOf(key, value)));
        return new HttpResponse(status, new Entries(textOf(cacheId), status, items, hash));
    }

    @Override
    public Batches<GetAllCacheEntriesResult<?, ?, ?>> entries() {
        final List<Object> items = new ArrayList<>();
        return batch -> {
            batch.getValues().forEach((key, value) -> items.add(itemOf(key, value)));
            return batch.isEndOfBatch() ? new HttpResponse(batch.getStatus(),
                    new Entries(textOf(batch.getCacheId()), batch.getStatus(), items, batch.getHash())) : null;
        };
    }

    @Override
    public Batches<AllTimersResult<?, ?>> timers() {
        final List<TimerInfo> timers = new ArrayList<>();
        return batch -> {
            batch.getTimers().forEach(timer -> timers.add(new TimerInfo(timer.timerType.name(),
                    textOf(timer.getCacheId()), textOf(timer.getKey()), timer.deadline)));
            return batch.isEndOfBatch() ? new HttpResponse(batch.getOperationStatus(),
                    new GetTimersResponse(batch.getOperationStatus(), timers)) : null;
        };
    }

    @Override
    public Batches<BulkCacheOpsResult<?, ?, ?>> bulk(String requestId) {
        final List<CacheOperationResponse> responses = new ArrayList<>();
        return batch -> {
            batch.getOperations().forEach(operation -> responses.add(new CacheOperationResponse(
                    operation.getRequestId(), operation.getOperationStatus(), textOf(operation.getCacheId()),
                    textOf(operation.getKey()), textOf(operation.getValue()))));
            return batch.isEndOfBatch() ? new HttpResponse(CacheOperationStatus.SUCCESS,
                    new BulkCacheOpsResponse(requestId, responses)) : null;
        };
    }

    private static Object itemOf(Object key, Object value) {
        return isCounter(value) ? new CounterItem(textOf(key), counterOf(value)) : new CacheItem(textOf(key), textOf(value));
    }

    private static boolean isCounter(Object value) {
        return value instanceof Long || value instanceof ReusableLong;
    }

    private static Long counterOf(Object value) {
        return value instanceof ReusableLong counter ? counter.value() : (Long) value;
    }

    /** Has the same JSON as the responses that clients read it into, for text and for counters. */
    private record Entries(String cacheId, CacheOperationStatus operationStatus, List<Object> items, long hash) {
    }
}
