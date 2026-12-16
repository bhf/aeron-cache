package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.requests.CreateCacheRequest;
import com.bhf.aeroncache.http.requests.PatchItemRequest;
import com.bhf.aeroncache.http.requests.PutItemRequest;
import com.bhf.aeroncache.http.requests.PutTimedItemRequest;
import com.bhf.aeroncache.http.responses.*;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.util.JsonRecyclerPools;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.jooby.Context;
import lombok.extern.log4j.Log4j2;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

@Log4j2
public class CacheRouteHandlers extends AbstractRouteHandlers<ReusableString, String> {

    static final Pattern specialCharacters = Pattern.compile("[$&+,:;=\\\\?@#|/'<>.^*()%!]");
    static final Set<String> invalidCacheNames = Set.of("bulkops", "timed");

    private static final ObjectReader PUT_ITEM_READER = JsonMapper.builder(
                    JsonFactory.builder().recyclerPool(JsonRecyclerPools.newLockFreePool()).build())
            .build()
            .readerFor(PutItemRequest.class);

    public CacheRouteHandlers(CacheRequestConsumingPublisher<ReusableString, ReusableString, ReusableString, String, String, String> cachePublisher) {
        super(cachePublisher);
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
    protected void onCreateSuccess(CreateCacheResponse response) {
        HttpApplication.allCaches.add(response.cacheId());
        HttpApplication.statsTracker.getTotalCaches().incrementAndGet();
    }

    @Override
    protected void onDeleteCacheSuccess(DeleteCacheResponse response) {
        HttpApplication.allCaches.remove(response.cacheId());
        HttpApplication.statsTracker.getTotalCaches().decrementAndGet();
    }

    @Override
    protected void onDeleteItemSuccess(DeleteItemResponse response) {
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
            CompletableFuture<GetItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getGetCacheEntryResultConsumer(future);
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
            CompletableFuture<GetCacheResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getGetAllCacheEntriesResultConsumer(future);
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
            PutItemRequest request = PUT_ITEM_READER.readValue(ctx.body().stream());
            if (log.isDebugEnabled()) {
                log.debug("Got put item request on cacheId {}, key {}, value {}",
                        cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<PutItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(request.key(), future);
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
            var request = ctx.body(PatchItemRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got patch item request on cacheId {}, key {}, value {}",
                        cacheId, key, request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<PatchItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getPatchValueResultConsumer(key, future);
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
            var request = ctx.body(PutTimedItemRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got put item request on cacheId {}, key {}, value {}, ttl {}",
                        cacheId, request.key(), request.value(), request.ttl());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<PutItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(request.key(), future);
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
