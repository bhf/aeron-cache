package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.encoding.HttpResponse;
import com.bhf.aeroncache.http.encoding.HttpResponses;
import com.bhf.aeroncache.http.requests.CreateCacheRequest;
import com.bhf.aeroncache.http.responses.*;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static com.bhf.aeroncache.http.handlers.CacheRouteHandlers.invalidCacheNames;
import static com.bhf.aeroncache.http.handlers.CacheRouteHandlers.specialCharacters;

@Log4j2
public class CountersRouteHandlers extends AbstractRouteHandlers<ReusableLong, Long> {

    public CountersRouteHandlers(CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, ReusableLong, String, String, Long> countersPublisher,
                                 HttpRequestParser requestParser, HttpResponses responses) {
        super(countersPublisher, requestParser, responses);
    }

    @Override
    protected void onCreateSuccess(String cacheId) {
        HttpApplication.allCounterCaches.add(cacheId);
    }

    @Override
    protected void onDeleteCacheSuccess(String cacheId) {
        HttpApplication.allCounterCaches.remove(cacheId);
    }

    /**
     * Handle getting details of available counter caches.
     *
     * @param context The context.
     * @return the response to render.
     */
    @Override
    public Object handleGetCachesRequest(Context context) {
        if (log.isDebugEnabled()) {
            log.debug("Got request to get all counter cache details");
        }
        List<CacheDetails> cacheDetails = new ArrayList<>();
        for (var l : HttpApplication.allCounterCaches) {
            var itemCount = HttpApplication.counterCacheToSize.getOrDefault(l, 0L);
            cacheDetails.add(new CacheDetails(l, itemCount));
        }
        return cacheDetails;
    }

    /**
     * Handle a request to get counter cache stats. Reconciles the tracked
     * counter caches against the counter cluster's view, keeping them
     * separate from the regular cache tracking.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    @Override
    public Object handleGetStatsRequest(Context ctx) {
        if (log.isDebugEnabled()) {
            log.debug("Got request to get counter cache stats");
        }

        try {
            var requestId = getRequestId(ctx);
            CompletableFuture<com.bhf.aeroncache.http.responses.CacheStats> future = new CompletableFuture<>();
            Consumer<CacheStatsResult<ReusableBytes>> consumer = HTTPConsumerUtils.getCacheStatsResultConsumer(future, HttpApplication.statsTracker, HttpApplication.counterCacheToSize, HttpApplication.allCounterCaches);

            publisher.getAllCacheStats(requestId, consumer);
            var response = future.get();

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter cache stats";
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    public Object handleGetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            if (log.isDebugEnabled()) {
                log.debug("Got get counter request on cacheId {}, key {}", cacheId, key);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<GetCacheEntryResult<ReusableBytes, ReusableBytes, ReusableLong>> consumer = HTTPConsumerUtils.getGetCacheEntryResultConsumer(responses, 0L, future);
            publisher.getCacheEntry(requestId, cacheId, key, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    public Object handleGetCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            if (log.isDebugEnabled()) {
                log.debug("Got get counter cache content request on cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableLong>> consumer = HTTPConsumerUtils.getGetAllCacheEntriesResultConsumer(responses, future);
            publisher.getCacheEntries(requestId, cacheId, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get counter cache content for cache ID " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    public Object handlePutItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = requestParser.parsePutCounter(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got put counter request on cacheId {}, key {}, value {}", cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(responses, request.key(), future);
            long ttl = 0;
            publisher.addCacheEntry(requestId, cacheId,
                    request.key(), request.value(), ttl, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to put counter from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    public Object handleIncrementItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = requestParser.parseIncrementCounter(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got increment counter request on cacheId {}, key {}, amount {}", cacheId, request.key(), request.amount());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<IncrementCounterResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getIncrementCounterResultConsumer(responses, future);
            long ttl = 0;
            publisher.incrementCounter(requestId, cacheId,
                    request.key(), request.amount(), ttl, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to increment counter from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    public Object handleDecrementItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = requestParser.parseDecrementCounter(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got decrement counter request on cacheId {}, key {}, amount {}", cacheId, request.key(), request.amount());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<DecrementCounterResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getDecrementCounterResultConsumer(responses, future);
            long ttl = 0;
            publisher.decrementCounter(requestId, cacheId,
                    request.key(), request.amount(), ttl, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to decrement counter from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    public Object handleSetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = requestParser.parseSetCounter(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got set counter request on cacheId {}, key {}, value {}", cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<SetCounterResult<ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getSetCounterResultConsumer(responses, future);
            long ttl = 0;
            publisher.setCounter(requestId, cacheId,
                    request.key(), request.value(), ttl, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to set counter from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    public Object handlePutTimedItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var request = requestParser.parsePutTimedCounter(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got put timed counter request on cacheId {}, key {}, value {}, ttl {}",
                        cacheId, request.key(), request.value(), request.ttl());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(responses, request.key(), future);
            long ttl = request.ttl();
            publisher.addCacheEntry(requestId, cacheId,
                    request.key(), request.value(), ttl, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to put timed counter from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    protected Object validateCreateRequest(CreateCacheRequest request, Context ctx) {
        if (specialCharacters.matcher(request.cacheId()).find()) {
            var errorMsg = "Cache ID shouldn't contain special characters";
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CACHE_ID_NO_SPECIAL_CHARACTERS,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }

        if (invalidCacheNames.contains(request.cacheId())) {
            var errorMsg = "Cache ID shouldn't be a reserved name";
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CACHE_ID_NO_RESERVED_NAMES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }

        return null;
    }
}
