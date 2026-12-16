package com.bhf.aeroncache.http.handlers;

import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.http.requests.CreateCacheRequest;
import com.bhf.aeroncache.http.requests.DecrementCounterRequest;
import com.bhf.aeroncache.http.requests.IncrementCounterRequest;
import com.bhf.aeroncache.http.requests.PutCounterRequest;
import com.bhf.aeroncache.http.requests.PutTimedCounterRequest;
import com.bhf.aeroncache.http.requests.SetCounterRequest;
import com.bhf.aeroncache.http.responses.*;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.types.ReusableString;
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

    public CountersRouteHandlers(CacheRequestConsumingPublisher<ReusableString, ReusableString, ReusableLong, String, String, Long> countersPublisher) {
        super(countersPublisher);
    }

    @Override
    protected void onCreateSuccess(CreateCacheResponse response) {
        HttpApplication.allCounterCaches.add(response.cacheId());
    }

    @Override
    protected void onDeleteCacheSuccess(DeleteCacheResponse response) {
        HttpApplication.allCounterCaches.remove(response.cacheId());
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
            Consumer<CacheStatsResult<ReusableString>> consumer = HTTPConsumerUtils.getCacheStatsResultConsumer(future, HttpApplication.statsTracker, HttpApplication.counterCacheToSize, HttpApplication.allCounterCaches);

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
            CompletableFuture<GetCounterResponse> future = new CompletableFuture<>();
            Consumer<GetCacheEntryResult<ReusableString, ReusableString, ReusableLong>> consumer = c -> {
                if (log.isDebugEnabled()) {
                    log.debug("Get counter response from cluster on cacheId {}, key {}, value {}", c.getCacheId(),
                            c.getEntryKey(), c.getEntryValue());
                }
                var noCache = c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE;
                var response = noCache ?
                        new GetCounterResponse("0", "NA", 0L, c.getStatus()) :
                        new GetCounterResponse(c.getCacheId().value().toString(), c.getEntryKey().value().toString(),
                                c.getEntryValue().value(), c.getStatus());
                future.complete(response);
            };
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
            CompletableFuture<GetCountersResponse> future = new CompletableFuture<>();
            final List<CounterItem> accumulated = new ArrayList<>();
            Consumer<GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableLong>> consumer = c -> {
                if (log.isDebugEnabled()) {
                    log.debug("Get counter cache content response batch from cluster on cacheId {}, endOfBatch {}", c.getCacheId(), c.isEndOfBatch());
                }
                var noCache = c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE;
                if (noCache) {
                    future.complete(new GetCountersResponse(c.getCacheId().toString(), CacheOperationStatus.UNKNOWN_CACHE, List.of()));
                    return;
                }
                c.getValues().forEach((key, value) -> accumulated.add(new CounterItem(key.value(), value.value())));
                if (c.isEndOfBatch()) {
                    future.complete(new GetCountersResponse(c.getCacheId().toString(), c.getStatus(), new ArrayList<>(accumulated)));
                }
            };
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
            var request = ctx.body(PutCounterRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got put counter request on cacheId {}, key {}, value {}", cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<PutItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(request.key(), future);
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
            var request = ctx.body(IncrementCounterRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got increment counter request on cacheId {}, key {}, amount {}", cacheId, request.key(), request.amount());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<IncrementCounterResponse> future = new CompletableFuture<>();
            Consumer<IncrementCounterResult<ReusableString, ReusableString>> consumer = c -> {
                if (log.isDebugEnabled()) {
                    log.debug("Increment counter response from cluster on cacheId {}, key {}, value {}", c.getCacheId(),
                            c.getKey(), c.getCounterValue());
                }
                var noCache = c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE;
                var response = noCache ?
                        new IncrementCounterResponse("0", "NA", 0L, c.getStatus()) :
                        new IncrementCounterResponse(c.getCacheId().value().toString(), c.getKey().value().toString(),
                                c.getCounterValue(), c.getStatus());
                future.complete(response);
            };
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
            var request = ctx.body(DecrementCounterRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got decrement counter request on cacheId {}, key {}, amount {}", cacheId, request.key(), request.amount());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<DecrementCounterResponse> future = new CompletableFuture<>();
            Consumer<DecrementCounterResult<ReusableString, ReusableString>> consumer = c -> {
                if (log.isDebugEnabled()) {
                    log.debug("Decrement counter response from cluster on cacheId {}, key {}, value {}", c.getCacheId(),
                            c.getKey(), c.getCounterValue());
                }
                var noCache = c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE;
                var response = noCache ?
                        new DecrementCounterResponse("0", "NA", 0L, c.getStatus()) :
                        new DecrementCounterResponse(c.getCacheId().value().toString(), c.getKey().value().toString(),
                                c.getCounterValue(), c.getStatus());
                future.complete(response);
            };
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
            var request = ctx.body(SetCounterRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got set counter request on cacheId {}, key {}, value {}", cacheId, request.key(), request.value());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<SetCounterResponse> future = new CompletableFuture<>();
            Consumer<SetCounterResult<ReusableString, ReusableString>> consumer = c -> {
                if (log.isDebugEnabled()) {
                    log.debug("Set counter response from cluster on cacheId {}, key {}, value {}", c.getCacheId(),
                            c.getKey(), c.getCounterValue());
                }
                var noCache = c.getStatus() == CacheOperationStatus.UNKNOWN_CACHE;
                var response = noCache ?
                        new SetCounterResponse("0", "NA", 0L, c.getStatus()) :
                        new SetCounterResponse(c.getCacheId().value().toString(), c.getKey().value().toString(),
                                c.getCounterValue(), c.getStatus());
                future.complete(response);
            };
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
            var request = ctx.body(PutTimedCounterRequest.class);
            if (log.isDebugEnabled()) {
                log.debug("Got put timed counter request on cacheId {}, key {}, value {}, ttl {}",
                        cacheId, request.key(), request.value(), request.ttl());
            }

            var requestId = getRequestId(ctx);
            CompletableFuture<PutItemResponse> future = new CompletableFuture<>();
            var consumer = HTTPConsumerUtils.getAddCacheEntryResultConsumer(request.key(), future);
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
