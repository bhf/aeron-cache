package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.encoding.HttpResponse;
import com.bhf.aeroncache.http.encoding.HttpResponses;
import com.bhf.aeroncache.http.requests.CreateCacheRequest;
import com.bhf.aeroncache.http.responses.*;
import com.bhf.aeroncache.http.responses.CacheStats;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import io.opentelemetry.api.trace.Span;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Shared route handlers for a single cache flavour (regular caches or counters).
 *
 * <p>Ported from the Javalin gateway to Jooby: each handler takes a Jooby {@link Context}, reads path
 * parameters and the request body from it, and <b>returns</b> the response object (a POJO rendered as
 * JSON by Jooby's Jackson module) instead of writing it onto the context. The response status is set on
 * the context before returning; the HTTP contract (status codes and JSON shapes) is unchanged.</p>
 */
@Log4j2
public abstract class AbstractRouteHandlers<V extends Reusable, BV> {

    protected final CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, V, String, String, BV> publisher;

    /** The selected inbound-body parser (Jackson or dsl-json arm of the {@code HTTP_JSON_IMPL} A/B). */
    protected final HttpRequestParser requestParser;

    /** Builds the responses, in the form that the same A/B selects. */
    protected final HttpResponses responses;

    protected AbstractRouteHandlers(CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, V, String, String, BV> publisher,
                                    HttpRequestParser requestParser, HttpResponses responses) {
        this.publisher = publisher;
        this.requestParser = requestParser;
        this.responses = responses;
    }

    /**
     * Handle a request to get cache stats.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetStatsRequest(Context ctx) {
        if (log.isDebugEnabled()) {
            log.debug("Got request to get cache stats");
        }

        try {
            var requestId = getRequestId(ctx);
            CompletableFuture<CacheStats> future = new CompletableFuture<>();
            Consumer<CacheStatsResult<ReusableBytes>> consumer = HTTPConsumerUtils.getCacheStatsResultConsumer(future, HttpApplication.statsTracker, HttpApplication.cacheToSize, HttpApplication.allCaches);

            publisher.getAllCacheStats(requestId, consumer);
            var response = future.get();

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache stats";
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get all pending TTL removal timers across caches and counter caches.
     *
     * @param ctx The request context.
     * @return the response to render.
     */
    public Object handleGetTimersRequest(Context ctx) {
        if (log.isDebugEnabled()) {
            log.debug("Got request to get all timers");
        }

        try {
            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<AllTimersResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getAllTimersResultConsumer(responses, future);

            publisher.getAllTimers(requestId, consumer);
            var response = future.get();

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get all timers";
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle getting details of available caches.
     *
     * @param context The context.
     * @return the response to render.
     */
    public Object handleGetCachesRequest(Context context) {
        if (log.isDebugEnabled()) {
            log.debug("Got request to get all cache details");
        }
        List<CacheDetails> cacheDetails = new ArrayList<>();
        for (var l : HttpApplication.allCaches) {
            var itemCount = HttpApplication.cacheToSize.getOrDefault(l, 0L);
            cacheDetails.add(new CacheDetails(l, itemCount));
        }
        return cacheDetails;
    }

    /**
     * Handle a request to clear a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleClearCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            if (log.isDebugEnabled()) {
                log.debug("Got clear request on cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<ClearCacheResult<ReusableBytes>> consumer = HTTPConsumerUtils.getClearCacheResultConsumer(responses, cacheId, future);
            publisher.clearCache(requestId, cacheId, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to clear cache with ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to create a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleCreateCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = new CreateCacheRequest(cacheId);
            if (log.isDebugEnabled()) {
                log.debug("Got create cache request on cacheId {}", cacheId);
            }

            var invalid = validateCreateRequest(request, ctx);
            if (invalid != null) {
                return invalid;
            }

            var requestId = getRequestId(ctx);

            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<CreateCacheResult<ReusableBytes>> consumer = HTTPConsumerUtils.getCreateCacheResultConsumer(responses, future);
            publisher.sendCreateCache(requestId, cacheId, consumer);

            var response = future.get();

            if (response.operationStatus() == CacheOperationStatus.SUCCESS) {
                onCreateSuccess(cacheId);
            }

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to create cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to delete a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleDeleteCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            if (log.isDebugEnabled()) {
                log.debug("Got delete cache request for cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<DeleteCacheResult<ReusableBytes>> consumer = HTTPConsumerUtils.getDeleteCacheResultConsumer(responses, future);
            publisher.deleteCache(requestId, cacheId, consumer);

            var response = future.get();

            if (response.operationStatus() == CacheOperationStatus.SUCCESS) {
                onDeleteCacheSuccess(cacheId);
            }

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to delete cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to get the content hash of a cache (or counter cache), recomputed by the cluster
     * only if it has gone stale. Shared by both cache flavours.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleGetCacheHashRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            if (log.isDebugEnabled()) {
                log.debug("Got get cache hash request for cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<GetCacheHashResult<ReusableBytes>> consumer = HTTPConsumerUtils.getGetCacheHashResultConsumer(responses, future);
            publisher.getCacheHash(requestId, cacheId, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache hash for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to delete an item from a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleDeleteItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            if (log.isDebugEnabled()) {
                log.debug("Got delete item request on cacheId {}, key {}",
                        cacheId, key);
            }

            var requestId = getRequestId(ctx);

            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<RemoveCacheEntryResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getRemoveCacheEntryResultConsumer(responses, future);
            publisher.removeCacheEntry(requestId, cacheId, key, consumer);

            var response = future.get();

            if (response.operationStatus() == CacheOperationStatus.SUCCESS) {
                onDeleteItemSuccess();
            }

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg =
                    "Badly formed request to delete item with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Handle a request to cancel a scheduled removal of an item from a cache.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public Object handleCancelItemRemovalRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            if (log.isDebugEnabled()) {
                log.debug("Got cancel item removal request on cacheId {}, key {}",
                        cacheId, key);
            }

            var requestId = getRequestId(ctx);

            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<CancelItemRemovalResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getCancelItemRemovalResultConsumer(responses, future);
            publisher.cancelItemRemoval(requestId, cacheId, key, consumer);

            var response = future.get();

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg =
                    "Badly formed request to cancel removal of item with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Validate a create-cache request. Returns {@code null} when the request is valid; otherwise sets the
     * error status on the context and returns the error response to render.
     *
     * @param request the create-cache request.
     * @param ctx     the context.
     * @return the error response to render, or {@code null} when valid.
     */
    protected Object validateCreateRequest(CreateCacheRequest request, Context ctx) {
        return null;
    }

    protected void onCreateSuccess(String cacheId) {
    }

    protected void onDeleteCacheSuccess(String cacheId) {
    }

    protected void onDeleteItemSuccess() {
    }

    public abstract Object handleGetItemRequest(Context ctx);

    public abstract Object handleGetCacheRequest(Context ctx);

    public abstract Object handlePutItemRequest(Context ctx);

    public abstract Object handlePutTimedItemRequest(Context ctx);

    /**
     * Read a path parameter without throwing, for use when building error messages in a catch block.
     *
     * @param ctx  the context.
     * @param name the path parameter name.
     * @return the value, or an empty string if it is absent.
     */
    protected static String pathValue(Context ctx, String name) {
        try {
            return ctx.path(name).value("");
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Read the request body as a string without throwing, for use when building error messages.
     *
     * @param ctx the context.
     * @return the body text, or an empty string if it is unavailable.
     */
    protected static String safeBody(Context ctx) {
        try {
            return ctx.body().value();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Build the requestId based on whether tracing is enabled.
     *
     * @param ctx The Context.
     * @return A requestId
     */
    public static String getRequestId(Context ctx) {
        return HttpApplication.tracingServiceName != null ? getTraceBasedRequestId(ctx) : UUID.randomUUID().toString();
    }

    /**
     * Use the current span and trace Ids to build a requestId to
     * be sent to the Aeron Cache cluster.
     *
     * @param ctx The Context.
     * @return A requestId
     */
    static String getTraceBasedRequestId(Context ctx) {
        var currentSpanId = Span.current().getSpanContext().getSpanId();
        var currentTraceId = Span.current().getSpanContext().getTraceId();
        if (log.isDebugEnabled()) {
            log.debug("Creating requestId using traceID {} and spanID {}", currentTraceId, currentSpanId);
        }
        return currentTraceId + "@" + currentSpanId;
    }
}
