package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Builds the responses to cache requests from the cluster's results or the near cache. Ids, keys and values can be given
 * as text or as bytes. They are only read during the call, so they can be reused as soon as it returns.
 */
public interface HttpResponses {

    /** The response to creating, deleting or clearing a cache. */
    HttpResponse cache(Object cacheId, CacheOperationStatus status);

    /** The response to changing an item, without its value. */
    HttpResponse item(Object cacheId, Object key, CacheOperationStatus status);

    /** The response to reading an item or changing a counter. A counter's value is written as a number. */
    HttpResponse item(Object cacheId, Object key, Object value, CacheOperationStatus status);

    HttpResponse hash(Object cacheId, CacheOperationStatus status, long hash);

    /**
     * The response to reading a whole cache.
     *
     * @param entries passes each key and value to the visitor that it is given.
     */
    HttpResponse entries(Object cacheId, CacheOperationStatus status, Consumer<BiConsumer<Object, Object>> entries,
                         long hash);

    /** Collects the batches of one read of a whole cache. */
    Batches<GetAllCacheEntriesResult<?, ?, ?>> entries();

    /** Collects the batches of one read of the timers. */
    Batches<AllTimersResult<?, ?>> timers();

    /** Collects the batches of results for one bulk request. */
    Batches<BulkCacheOpsResult<?, ?, ?>> bulk(String requestId);

    /** Collects the batches that answer a single request. */
    interface Batches<R> {

        /** Add the next batch, returning the response if it was the last one or {@code null} if there are more. */
        HttpResponse add(R batch);
    }
}
