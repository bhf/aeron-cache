package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.CounterItem;
import com.bhf.aeroncache.http.responses.GetCacheHashResponse;
import com.bhf.aeroncache.http.responses.GetCounterResponse;
import com.bhf.aeroncache.http.responses.GetCountersResponse;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.subscription.NearCacheCoordinator;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static com.bhf.aeroncache.http.handlers.AbstractRouteHandlers.pathValue;

/**
 * Handlers for near counter cache reads and their management endpoints.
 */
@Log4j2
public class CountersNearCacheRouteHandlers {

    private final NearCacheManager<Object> nearCacheManager;
    private final NearCacheCoordinator nearCacheCoordinator;
    private final Supplier<AeronCache> clusterSupplier;

    /**
     * @param nearCacheManager     the local near counters store kept warm by subscription updates.
     * @param nearCacheCoordinator the near cache management API (prime / stop / warm listing), backed by
     *                             {@code nearCacheManager}.
     * @param clusterSupplier      supplies the current cluster connection for prime/stop requests.
     */
    public CountersNearCacheRouteHandlers(NearCacheManager<Object> nearCacheManager,
                                          NearCacheCoordinator nearCacheCoordinator,
                                          Supplier<AeronCache> clusterSupplier) {
        this.nearCacheManager = nearCacheManager;
        this.nearCacheCoordinator = nearCacheCoordinator;
        this.clusterSupplier = clusterSupplier;
    }

    /**
     * List the counter caches currently held warm in the near cache, with their local item counts.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetNearCachesRequest(Context ctx) {
        log.info("Got request to list warm near counter caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCacheCoordinator.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCacheCoordinator.nearCacheItemCount(cacheId)));
        }
        ctx.setResponseCode(HTTPStatusUtils.OK);
        return warmCaches;
    }

    /**
     * Stop near caching a counter cache: drop the internal subscription and remove the local copy.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleStopNearCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got request to stop near caching counters cacheId {}", cacheId);

            var wasCached = nearCacheCoordinator.stopNearCaching(clusterSupplier.get(), cacheId);

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to stop near caching counters cacheId " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Prime a near counter cache up front: start the internal near cache subscription (requesting a
     * snapshot) so the local copy is warmed before any read or hydrating subscription arrives. Idempotent -
     * priming a cache that is already warm succeeds with {@code wasAlreadyWarm=true} and does not
     * re-subscribe.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handlePrimeNearCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got request to prime near caching counters cacheId {}", cacheId);

            var primed = nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to prime near caching counters cacheId " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get a counter from a counter cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            log.info("Got get near counter request on cacheId {}, key {}", cacheId, key);

            if (nearCacheManager.contains(cacheId)) {
                var localCache = nearCacheManager.get(cacheId);
                if (localCache.containsKey(key)) {
                    var result = localCache.get(key);
                    ctx.setResponseCode(HTTPStatusUtils.OK);
                    return new GetCounterResponse(cacheId, key, (Long) result, CacheOperationStatus.SUCCESS);
                }
            }

            nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_KEY));
            return new GetCounterResponse(cacheId, key, 0L, CacheOperationStatus.UNKNOWN_KEY);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get a whole counter cache snapshot from the local near cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got get near counter cache content request on cacheId {}", cacheId);

            if (nearCacheManager.contains(cacheId)) {
                var localCache = nearCacheManager.get(cacheId);
                var snapshot = localCache.snapshot();
                var items = snapshot.entrySet().stream()
                        .map(e -> new CounterItem(e.getKey(), (Long) e.getValue()))
                        .toList();
                // Hash the local copy the same way the cluster hashes its counter cache, so the two are comparable.
                var hash = ContentHashes.hashOf(snapshot, new NoOpStreamingHasher<>());
                var response = new GetCountersResponse(cacheId, CacheOperationStatus.SUCCESS, items, hash);
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.SUCCESS));
                return response;
            } else {
                nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_CACHE));
                return new GetCountersResponse(cacheId, CacheOperationStatus.UNKNOWN_CACHE, List.of(), 0L);
            }
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter cache content for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request for a counter cache's content hash, computed from the local near cache snapshot the
     * same way the cluster hashes its counter cache, so the two are comparable. A miss primes the near cache
     * and returns {@code UNKNOWN_CACHE} rather than reading through to the cluster.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetCacheHashRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got get near counter cache hash request on cacheId {}", cacheId);

            if (nearCacheManager.contains(cacheId)) {
                var localCache = nearCacheManager.get(cacheId);
                var snapshot = localCache.snapshot();
                var hash = ContentHashes.hashOf(snapshot, new NoOpStreamingHasher<>());
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.SUCCESS));
                return new GetCacheHashResponse(cacheId, CacheOperationStatus.SUCCESS, hash);
            } else {
                nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_CACHE));
                return new GetCacheHashResponse(cacheId, CacheOperationStatus.UNKNOWN_CACHE, 0L);
            }
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter cache hash for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }
}
