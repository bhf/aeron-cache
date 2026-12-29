package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.CacheStatsTracker;
import com.bhf.aeroncache.http.encoding.HttpResponse;
import com.bhf.aeroncache.http.encoding.HttpResponses;
import com.bhf.aeroncache.http.responses.CacheStats;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.types.ReusableBytes;
import lombok.extern.log4j.Log4j2;
import org.jetbrains.annotations.NotNull;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Consumers of the cluster's results, each of which completes a request's response. A result is reused once its consumer
 * returns, so nothing may keep a reference to its ids, keys or values.
 */
@Log4j2
public class HTTPConsumerUtils {

    @NotNull
    public static Consumer<CacheStatsResult<ReusableBytes>> getCacheStatsResultConsumer(
            CompletableFuture<CacheStats> future,
            CacheStatsTracker statsTracker,
            Map<String, Long> cacheToSize,
            Set<String> allCaches) {
        return c -> {
            if (log.isDebugEnabled()) {
                log.debug("Got cache stats, requestId {}", c.getRequestId());
            }
            int totalOps = statsTracker.getTotalOpsCount().get();
            int totalCaches = 0;
            int totalItems = 0;

            var stats = c.getStats();
            Set<String> latestCaches = new HashSet<>();
            for (var x : stats) {
                totalCaches++;
                totalItems += x.size;
                var cacheId = x.getCacheId().asString();
                latestCaches.add(cacheId);
                cacheToSize.put(cacheId, x.size);
            }

            allCaches.retainAll(latestCaches);
            allCaches.addAll(latestCaches);

            var statsTrackerStats = statsTracker.getCacheStats();
            var response = new CacheStats(totalOps, totalCaches, totalItems, statsTrackerStats.errorCount());
            future.complete(response);
        };
    }

    @NotNull
    public static Consumer<CreateCacheResult<ReusableBytes>> getCreateCacheResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got create cache response from cluster on cacheId {}", c.getCacheId());
            future.complete(responses.cache(c.getCacheId(), c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<DeleteCacheResult<ReusableBytes>> getDeleteCacheResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got delete cache response from cluster on cacheId {}", c.getCacheId());
            future.complete(responses.cache(c.getCacheId(), c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<ClearCacheResult<ReusableBytes>> getClearCacheResultConsumer(HttpResponses responses, String cacheId, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got clear cache response from cluster on cacheId {}", c.getCacheId());
            future.complete(responses.cache(cacheId, c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<RemoveCacheEntryResult<ReusableBytes, ReusableBytes>> getRemoveCacheEntryResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got delete item response from cluster on cacheId {}, key {}", c.getCacheId(), c.getKey());
            future.complete(responses.item(c.getCacheId(), c.getKey(), c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<CancelItemRemovalResult<ReusableBytes, ReusableBytes>> getCancelItemRemovalResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got cancel item removal response from cluster on cacheId {}, key {}", c.getCacheId(), c.getKey());
            future.complete(responses.item(c.getCacheId(), c.getKey(), c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<AddCacheEntryResult<ReusableBytes, ReusableBytes>> getAddCacheEntryResultConsumer(HttpResponses responses, String key, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got put item response from cluster on cacheId {}", c.getCacheId());
            future.complete(responses.item(c.getCacheId(), key, c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<PatchValueResult<ReusableBytes, ReusableBytes, ReusableBytes>> getPatchValueResultConsumer(HttpResponses responses, String key, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Got patch item response from cluster on cacheId {}, key {}", c.getCacheId(), key);
            future.complete(responses.item(c.getCacheId(), key, c.getStatus()));
        };
    }

    /** For an item or a counter, whose value in the response to an unknown cache is {@code noValue}. */
    @NotNull
    public static <V extends Reusable> Consumer<GetCacheEntryResult<ReusableBytes, ReusableBytes, V>> getGetCacheEntryResultConsumer(HttpResponses responses, Object noValue, CompletableFuture<HttpResponse> future) {
        return c -> {
            log.debug("Get item response from cluster on cacheId {}, key {}, value {}", c.getCacheId(), c.getEntryKey(), c.getEntryValue());
            future.complete(itemWithValue(responses, c.getCacheId(), c.getEntryKey(), c.getEntryValue(), noValue, c.getStatus()));
        };
    }

    @NotNull
    public static Consumer<IncrementCounterResult<ReusableBytes, ReusableBytes>> getIncrementCounterResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> future.complete(counter(responses, c.getCacheId(), c.getKey(), c.getCounterValue(), c.getStatus()));
    }

    @NotNull
    public static Consumer<DecrementCounterResult<ReusableBytes, ReusableBytes>> getDecrementCounterResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> future.complete(counter(responses, c.getCacheId(), c.getKey(), c.getCounterValue(), c.getStatus()));
    }

    @NotNull
    public static Consumer<SetCounterResult<ReusableBytes, ReusableBytes>> getSetCounterResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> future.complete(counter(responses, c.getCacheId(), c.getKey(), c.getCounterValue(), c.getStatus()));
    }

    private static HttpResponse counter(HttpResponses responses, ReusableBytes cacheId, ReusableBytes key, Long value, CacheOperationStatus status) {
        log.debug("Counter response from cluster on cacheId {}, key {}, value {}", cacheId, key, value);
        return itemWithValue(responses, cacheId, key, value, 0L, status);
    }

    private static HttpResponse itemWithValue(HttpResponses responses, ReusableBytes cacheId, ReusableBytes key, Object value, Object noValue, CacheOperationStatus status) {
        return status == CacheOperationStatus.UNKNOWN_CACHE
                ? responses.item("0", "NA", noValue, status)
                : responses.item(cacheId, key, value, status);
    }

    @NotNull
    public static Consumer<GetCacheHashResult<ReusableBytes>> getGetCacheHashResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        return c -> {
            if (log.isDebugEnabled()) {
                log.debug("Got cache hash response from cluster on cacheId {}, status {}, hash {}", c.getCacheId(), c.getStatus(), c.getHash());
            }
            future.complete(responses.hash(c.getCacheId(), c.getStatus(), c.getHash()));
        };
    }

    @NotNull
    public static <V extends Reusable> Consumer<GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, V>> getGetAllCacheEntriesResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        final var batches = responses.entries();
        return c -> {
            if (log.isDebugEnabled()) {
                log.debug("Get cache content response batch from cluster on cacheId {}, endOfBatch {}", c.getCacheId(), c.isEndOfBatch());
            }
            if (c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE) {
                future.complete(responses.entries(c.getCacheId(), CacheOperationStatus.UNKNOWN_CACHE, visitor -> { }, 0L));
                return;
            }
            completeIfLast(future, batches.add(c));
        };
    }

    @NotNull
    public static Consumer<AllTimersResult<ReusableBytes, ReusableBytes>> getAllTimersResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future) {
        final var batches = responses.timers();
        return c -> {
            if (log.isDebugEnabled()) {
                log.debug("Get all timers response batch from cluster, requestId {}, endOfBatch {}", c.getRequestId(), c.isEndOfBatch());
            }
            completeIfLast(future, batches.add(c));
        };
    }

    @NotNull
    public static Consumer<BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableBytes>> getBulkCacheOpsResultConsumer(HttpResponses responses, CompletableFuture<HttpResponse> future, String requestId) {
        final var batches = responses.bulk(requestId);
        return c -> completeIfLast(future, batches.add(c));
    }

    private static void completeIfLast(CompletableFuture<HttpResponse> future, HttpResponse response) {
        if (response != null) {
            future.complete(response);
        }
    }
}
