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
import io.javalin.http.Context;
import lombok.extern.log4j.Log4j2;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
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
    protected boolean isCreateRequestValid(CreateCacheRequest request, Context ctx) {
        if (specialCharacters.matcher(request.cacheId()).find()) {
            var errorMsg = "Cache ID shouldn't contain special characters";
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CACHE_ID_NO_SPECIAL_CHARACTERS,
                    CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
            return false;
        }

        if (invalidCacheNames.contains(request.cacheId())) {
            var errorMsg = "Cache ID shouldn't be a reserved name";
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CACHE_ID_NO_RESERVED_NAMES,
                    CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
            return false;
        }

        return true;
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
    public void handleGetItemRequest(Context ctx) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            var key = ctx.pathParam("key");
            if (log.isDebugEnabled()) {
                log.debug("Got get item request on cacheId {}, key {}",
                        cacheId, key);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<GetItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getGetCacheEntryResultConsumer(future);
            publisher.getCacheEntry(requestId, cacheId, key, consumer);

            var response = future.get();
            ctx.status(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg =
                    "Badly formed request to get item with key " + ctx.pathParam("key") + " from cache with Id: " + ctx.pathParam("cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    @Override
    public void handleGetCacheRequest(Context ctx) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            if (log.isDebugEnabled()) {
                log.debug("Got get cache content request on cacheId {}", cacheId);
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<GetCacheResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getGetAllCacheEntriesResultConsumer(future);
            publisher.getCacheEntries(requestId, cacheId, consumer);

            var response = future.get();
            ctx.status(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to get cache content for cache ID " + ctx.pathParam("cacheId");
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    @Override
    public void handlePutItemRequest(Context ctx) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            PutItemRequest request = PUT_ITEM_READER.readValue(ctx.bodyAsBytes());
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

            ctx.status(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to put item from request: " + ctx.body();
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    public void handlePatchItemRequest(Context ctx) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            var key = ctx.pathParam("key");
            var request = ctx.bodyAsClass(PatchItemRequest.class);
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
            ctx.status(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to patch item from request: " + ctx.body();
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    @Override
    public void handlePutTimedItemRequest(Context ctx) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            var request = ctx.bodyAsClass(PutTimedItemRequest.class);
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

            ctx.status(HTTPStatusUtils.getHTTPCode(response.operationStatus()));
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg = "Badly formed request to put timed item from request: " + ctx.body();
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }
}
