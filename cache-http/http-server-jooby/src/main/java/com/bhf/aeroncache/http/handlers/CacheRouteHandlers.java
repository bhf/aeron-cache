package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.encoding.HttpResponse;
import com.bhf.aeroncache.http.encoding.HttpResponses;
import com.bhf.aeroncache.http.requests.CreateCacheRequest;
import com.bhf.aeroncache.http.requests.PutItemRequest;
import com.bhf.aeroncache.http.responses.*;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import lombok.extern.log4j.Log4j2;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;

@Log4j2
public class CacheRouteHandlers extends AbstractRouteHandlers<ReusableBytes, String> {

    static final Pattern specialCharacters = Pattern.compile("[$&+,:;=\\\\?@#|/'<>.^*()%!]");
    static final Set<String> invalidCacheNames = Set.of("bulkops", "timed");

    public CacheRouteHandlers(CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, ReusableBytes, String, String, String> cachePublisher,
                              HttpRequestParser requestParser, HttpResponses responses) {
        super(cachePublisher, requestParser, responses);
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

    @Override
    protected void onCreateSuccess(String cacheId) {
        HttpApplication.allCaches.add(cacheId);
        HttpApplication.statsTracker.getTotalCaches().incrementAndGet();
    }

    @Override
    protected void onDeleteCacheSuccess(String cacheId) {
        HttpApplication.allCaches.remove(cacheId);
        HttpApplication.statsTracker.getTotalCaches().decrementAndGet();
    }

    @Override
    protected void onDeleteItemSuccess() {
        HttpApplication.statsTracker.getTotalItems().decrementAndGet();
    }

    @Override
    public Object handleGetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            if (log.isDebugEnabled()) {
                log.debug("Got get item request on cacheId {}, key {}",
                        cacheId, key);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<GetCacheEntryResult<ReusableBytes, ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getGetCacheEntryResultConsumer(responses, "NA", future);
            publisher.getCacheEntry(requestId, cacheId, key, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg =
                    "Badly formed request to get item with key " + pathValue(ctx, "key") + " from cache with Id: " + pathValue(ctx, "cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    @Override
    public Object handleGetCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            if (log.isDebugEnabled()) {
                log.debug("Got get cache content request on cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<GetAllCacheEntriesResult<ReusableBytes, ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getGetAllCacheEntriesResultConsumer(responses, future);
            publisher.getCacheEntries(requestId, cacheId, consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache content for cache ID " + pathValue(ctx, "cacheId");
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
            PutItemRequest request = requestParser.parsePutItem(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got put item request on cacheId {}, key {}, value {}",
                        cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(responses, request.key(), future);
            long ttl = 0;
            publisher.addCacheEntry(requestId, cacheId,
                    request.key(), request.value(), ttl, consumer);

            var response = future.get();

            if (response.operationStatus() == CacheOperationStatus.SUCCESS) {
                HttpApplication.statsTracker.getTotalItems().incrementAndGet();
            }

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            log.warn("Badly formed request to put item", e);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse("Badly formed request to put item",
                    ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    public Object handlePatchItemRequest(Context ctx) {
        try {
            var cacheId = ctx.path("cacheId").value();
            var key = ctx.path("key").value();
            var request = requestParser.parsePatchItem(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got patch item request on cacheId {}, key {}, value {}",
                        cacheId, key, request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getPatchValueResultConsumer(responses, key, future);
            publisher.patchValue(requestId, cacheId,
                    key, request.value(), consumer);

            var response = future.get();
            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to patch item from request: " + safeBody(ctx);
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
            var request = requestParser.parsePutTimedItem(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got put item request on cacheId {}, key {}, value {}, ttl {}",
                        cacheId, request.key(), request.value(), request.ttl());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(responses, request.key(), future);
            long ttl = request.ttl();
            publisher.addCacheEntry(requestId, cacheId,
                    request.key(), request.value(), ttl, consumer);

            var response = future.get();

            if (response.operationStatus() == CacheOperationStatus.SUCCESS) {
                HttpApplication.statsTracker.getTotalItems().incrementAndGet();
            }

            ctx.setResponseCode(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            return response;
        } catch (Exception e) {
            var errorMsg = "Badly formed request to put timed item from request: " + safeBody(ctx);
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }
}
