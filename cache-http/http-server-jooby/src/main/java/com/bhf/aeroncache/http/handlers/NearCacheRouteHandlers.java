package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.encoding.HttpResponses;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.subscription.NearCacheCoordinator;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.services.near.NearEntries;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static com.bhf.aeroncache.http.handlers.AbstractRouteHandlers.pathValue;

/**
 * Handlers for near cache.
 */
@Log4j2
public class NearCacheRouteHandlers {

    private final NearCacheManager<Object> nearCacheManager;
    private final NearCacheCoordinator nearCacheCoordinator;
    private final Supplier<AeronCache> clusterSupplier;
    private final HttpResponses responses;
    // Reused by each whole-cache read, which all run on the agent thread
    private final NearEntries nearEntries = new NearEntries();
    /** NoOp for now; swap for a real streaming hasher matching the cluster's to hash near-cache reads. */
    private final StreamingHasher<String> nearContentHasher = new NoOpStreamingHasher<>();

    /**
     * @param nearCacheManager     the local near cache store kept warm by subscription updates.
     * @param nearCacheCoordinator the near cache management API (prime / stop / warm listing), backed by
     *                             {@code nearCacheManager}.
     * @param clusterSupplier      supplies the current cluster connection for prime/stop requests.
     * @param responses            builds the responses to reads.
     */
    public NearCacheRouteHandlers(NearCacheManager<Object> nearCacheManager,
                                  NearCacheCoordinator nearCacheCoordinator,
                                  Supplier<AeronCache> clusterSupplier,
                                  HttpResponses responses) {
        this.nearCacheManager = nearCacheManager;
        this.nearCacheCoordinator = nearCacheCoordinator;
        this.clusterSupplier = clusterSupplier;
        this.responses = responses;
    }

    /**
     * List the caches currently held warm in the near cache, with their local item counts.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetNearCachesRequest(Context ctx) {
        log.info("Got request to list warm near caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCacheCoordinator.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCacheCoordinator.nearCacheItemCount(cacheId)));
        }
        ctx.setResponseCode(HTTPStatusUtils.OK);
        return warmCaches;
    }

    /**
     * Stop near caching a cache: drop the internal near cache subscription so updates stop flowing and
     * remove the local copy. Idempotent - stopping a cache that is not currently warm succeeds with
     * {@code wasCached=false}.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleStopNearCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got request to stop near caching cacheId {}", cacheId);

            var wasCached = nearCacheCoordinator.stopNearCaching(clusterSupplier.get(), cacheId);

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to stop near caching cacheId " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Prime a near cache up front: start the internal near cache subscription (requesting a snapshot) so
     * the local copy is warmed before any read or hydrating subscription arrives. Idempotent - priming a
     * cache that is already warm succeeds with {@code wasAlreadyWarm=true} and does not re-subscribe.
     *
     * <p>The snapshot that populates the local copy arrives asynchronously over the subscription, so a
     * {@code SUCCESS} response means priming was started; the item count becomes visible on the warm
     * caches listing shortly afterwards (the cache itself is listed as warm immediately).
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handlePrimeNearCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got request to prime near caching cacheId {}", cacheId);

            var primed = nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to prime near caching cacheId " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get an item from a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            log.info("Got get item request on cacheId {}, key {}", cacheId, key);

            if (nearCacheManager.contains(cacheId)) {
                var held = nearCacheManager.get(cacheId).getHeld(key);
                if (held != NearCacheManager.NEAR_CACHE_MISS) {
                    ctx.setResponseCode(HTTPStatusUtils.OK);
                    return responses.item(cacheId, key, held, CacheOperationStatus.SUCCESS);
                }
            }

            nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_KEY));
            return responses.item(cacheId, key, "", CacheOperationStatus.UNKNOWN_KEY);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get item with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get a whole cache snapshot from the local near cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got get cache content request on cacheId {}", cacheId);

            if (nearCacheManager.contains(cacheId)) {
                nearEntries.copyFrom(nearCacheManager.get(cacheId));
                // Hash the local copy the same way the cluster hashes its cache, so the two are comparable.
                var hash = nearEntries.hash(nearContentHasher);
                var response = responses.entries(cacheId, CacheOperationStatus.SUCCESS, nearEntries::forEach, hash);
                nearEntries.clear();
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.SUCCESS));
                return response;
            } else {
                nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_CACHE));
                return responses.entries(cacheId, CacheOperationStatus.UNKNOWN_CACHE, visitor -> { }, 0L);
            }
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache content for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request for a cache's content hash, computed from the local near cache snapshot the same
     * way the cluster hashes its cache, so the two are comparable. A miss primes the near cache and returns
     * {@code UNKNOWN_CACHE} rather than reading through to the cluster.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetCacheHashRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            log.info("Got get cache hash request on cacheId {}", cacheId);

            if (nearCacheManager.contains(cacheId)) {
                nearEntries.copyFrom(nearCacheManager.get(cacheId));
                var hash = nearEntries.hash(nearContentHasher);
                nearEntries.clear();
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.SUCCESS));
                return responses.hash(cacheId, CacheOperationStatus.SUCCESS, hash);
            } else {
                nearCacheCoordinator.primeNearCache(clusterSupplier.get(), cacheId);
                ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(CacheOperationStatus.UNKNOWN_CACHE));
                return responses.hash(cacheId, CacheOperationStatus.UNKNOWN_CACHE, 0L);
            }
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache hash for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }
}
