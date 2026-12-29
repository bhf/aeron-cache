package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.responses.CacheOperationResponse;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.models.results.CancelItemRemovalResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.DecrementCounterResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.models.results.GetAllCacheEntriesResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.models.results.GetCacheHashResult;
import com.bhf.aeroncache.models.results.IncrementCounterResult;
import com.bhf.aeroncache.models.results.PatchValueResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.models.results.SetCounterResult;
import com.bhf.aeroncache.ws.application.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.ws.application.WebsocketApplication;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulk;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulkResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommand;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommandResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiEntries;
import com.bhf.aeroncache.ws.bidi.messages.BidiError;
import com.bhf.aeroncache.ws.bidi.messages.BidiHash;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiStats;
import com.bhf.aeroncache.ws.bidi.messages.BidiTimers;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribe;
import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribeAck;
import com.bhf.aeroncache.ws.bidi.messages.BidiUnsubscribe;
import io.jooby.Body;
import io.jooby.Server;
import io.jooby.WebSocket;
import io.jooby.WebSocketCloseStatus;
import io.jooby.WebSocketConfigurer;
import io.jooby.WebSocketMessage;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Route handler for the bidirectional websocket endpoint.
 *
 * <p>The websocket counterpart of the Aeron gateway's {@code GatewayIngressAgent}: a single connection
 * carries the full cache/counter command surface plus dynamic subscribe/unsubscribe, correlated by a
 * client-supplied {@code correlationId}. Inbound JSON frames are decoded by {@link BidiMessageCodec} and
 * dispatched onto the shared {@link CacheSubscriptionRequestPublisher} instances (one for regular caches,
 * one for counters) &mdash; the same publishers the one-directional subscription routes use. Responses,
 * streamed entries/stats and streaming updates are written back over the same connection.</p>
 *
 * <p>Command result callbacks fire on the cluster egress listener thread, so all sends for a connection
 * are funnelled through a per-connection {@link BidiSession} whose {@code send} is synchronized, guarding
 * against a race with an inline error sent from the websocket receive thread.</p>
 */
@Log4j2
@SuppressWarnings({"unchecked", "rawtypes"})
public class BidiWsRouteHandler {

    /** The session id is generated on connect and carried on the websocket as this attribute. */
    private static final String SESSION_ID = "sessionId";

    private final CacheSubscriptionRequestPublisher cacheSubs;
    private final CacheSubscriptionRequestPublisher countersSubs;
    private final NearCacheManager<Object> cacheNearCache;
    private final NearCacheManager<Object> countersNearCache;
    private final WebGatewayMetrics metrics;
    // The codec implementation is selected by BIDI_JSON_IMPL (default jackson) so an allocation A/B can run both
    // the hand-rolled streaming-Jackson path and the dsl-json path from one build; both are byte-identical.
    private final BidiCodec codec = BidiCodecs.fromEnv();
    private final Map<String, BidiSession> sessions = new ConcurrentHashMap<>();

    public BidiWsRouteHandler(CacheSubscriptionRequestPublisher cacheSubs,
                              CacheSubscriptionRequestPublisher countersSubs,
                              NearCacheManager<Object> cacheNearCache,
                              NearCacheManager<Object> countersNearCache,
                              WebGatewayMetrics metrics) {
        this.cacheSubs = cacheSubs;
        this.countersSubs = countersSubs;
        this.cacheNearCache = cacheNearCache;
        this.countersNearCache = countersNearCache;
        this.metrics = metrics;
    }

    /**
     * Wire the websocket lifecycle callbacks for the bidirectional endpoint.
     *
     * @param configurer the websocket configurer.
     */
    public void handleBidi(WebSocketConfigurer configurer) {
        configurer.onConnect(this::onConnect);
        configurer.onMessage(this::onMessage);
        configurer.onClose(this::onClose);
        configurer.onError(this::onError);
    }

    private void onConnect(WebSocket ws) {
        if (!WebsocketApplication.isReady()) {
            log.warn("Rejecting BIDI connection: backend cache not connected");
            ws.close(WebSocketCloseStatus.SERVICE_OVERLOAD);
            return;
        }
        // The frame size limit (16MB, for bulk and large value frames) is applied globally via the
        // websocket.maxSize configuration, and keepalive is governed by websocket.idleTimeout - there is no
        // per-session Jetty tuning to do here.
        var sessionId = UUID.randomUUID().toString();
        ws.attribute(SESSION_ID, sessionId);
        sessions.put(sessionId, new BidiSession(ws, sessionId, codec));
        WebsocketApplication.registerSession(sessionId, ws);
        log.info("BIDI websocket connected, sessionId: {}", sessionId);
    }

    private void onMessage(WebSocket ws, WebSocketMessage frame) {
        var sessionId = sessionId(ws);
        var session = sessions.computeIfAbsent(sessionId, id -> new BidiSession(ws, id, codec));
        BidiClientMessage message;
        try {
            // Decode straight from the frame's UTF-8 bytes when the transport exposes them (it does: Jooby's
            // websocket message is a byte-array Body), avoiding a per-frame String; fall back to the text
            // value if a future transport does not.
            message = frame instanceof Body body ? codec.parse(body.bytes()) : codec.parse(frame.value());
        } catch (BidiProtocolException e) {
            log.warn("Rejecting malformed BIDI frame on sessionId {}: {}", sessionId, e.getMessage());
            session.send(BidiError.of(null, CacheOperationStatus.ERROR, e.getMessage()));
            return;
        }

        if (!WebsocketApplication.isReady()) {
            log.warn("Rejecting BIDI operation on sessionId {}: backend cache not connected", sessionId);
            session.send(BidiError.of(message.correlationId(), CacheOperationStatus.ERROR, "Backend cache not connected"));
            return;
        }

        // Marshal command dispatch onto the single agent thread (when the queued agent is active) so the
        // subscription services and near cache stay single-threaded. Per-session frame order is preserved: the
        // executor is FIFO and the route runs on the socket's event loop, which handles its frames in order.
        // Responses are sent back to the session asynchronously from the agent thread, so nothing waits here.
        final BidiClientMessage dispatchMessage = message;
        WebsocketApplication.onAgentThread(() -> {
            try {
                switch (dispatchMessage) {
                    case BidiCommand command -> {
                        metrics.recordOperation(command.op().name());
                        handleCommand(session, command);
                    }
                    case BidiSubscribe subscribe -> {
                        metrics.recordOperation("subscribe");
                        handleSubscribe(session, subscribe);
                    }
                    case BidiUnsubscribe unsubscribe -> {
                        metrics.recordOperation("unsubscribe");
                        handleUnsubscribe(session, unsubscribe);
                    }
                    case BidiBulk bulk -> {
                        metrics.recordOperation("bulkOps");
                        handleBulk(session, bulk);
                    }
                }
            } catch (Exception e) {
                log.warn("Error handling BIDI frame on sessionId {}", session.sessionId(), e);
                session.send(BidiError.of(dispatchMessage.correlationId(), CacheOperationStatus.ERROR, e.getMessage()));
            }
        });
    }

    private void onClose(WebSocket ws, WebSocketCloseStatus status) {
        var sessionId = sessionId(ws);
        log.info("BIDI websocket closed for sessionId: {}", sessionId);
        sessions.remove(sessionId);
        WebsocketApplication.deregisterSession(sessionId);
        // Marshal the teardown onto the agent thread so the subscription services stay single-threaded.
        var requestId = UUID.randomUUID().toString();
        var cluster = WebsocketApplication.getCache();
        WebsocketApplication.onAgentThread(() -> {
            cacheSubs.handleWsClosed(cluster, requestId, sessionId);
            countersSubs.handleWsClosed(cluster, requestId, sessionId);
        });
    }

    private void onError(WebSocket ws, Throwable cause) {
        var sessionId = sessionId(ws);
        if (Server.connectionLost(cause)) {
            // An ordinary disconnect, so not worth a stack trace.
            log.info("BIDI websocket connection lost on sessionId: {}: {}", sessionId, cause.toString());
        } else {
            log.warn("BIDI websocket error on sessionId: {}", sessionId, cause);
        }
        sessions.remove(sessionId);
        WebsocketApplication.deregisterSession(sessionId);
        var requestId = UUID.randomUUID().toString();
        var cluster = WebsocketApplication.getCache();
        WebsocketApplication.onAgentThread(() -> {
            cacheSubs.handleWsError(cluster, requestId, sessionId);
            countersSubs.handleWsError(cluster, requestId, sessionId);
        });
    }

    private static String sessionId(WebSocket ws) {
        return ws.attribute(SESSION_ID);
    }

    private void handleCommand(BidiSession session, BidiCommand command) {
        final String correlationId = requestId(command.correlationId());
        final String cacheId = command.cacheId();
        final String key = command.key();
        final String value = command.value();
        final long ttl = command.ttl();
        final long counterValue = command.counterValue();

        switch (command.op()) {
            case CREATE_CACHE -> cacheSubs.sendCreateCache(correlationId, cacheId,
                    (Consumer<CreateCacheResult>) o -> respondStatus(session, correlationId, ((CreateCacheResult) o).getStatus(), cacheId));
            case ADD_CACHE_ENTRY -> cacheSubs.addCacheEntry(correlationId, cacheId, key, value, ttl,
                    (Consumer<AddCacheEntryResult>) o -> respondStatus(session, correlationId, ((AddCacheEntryResult) o).getStatus(), cacheId, key, null));
            case PATCH_CACHE_ENTRY -> cacheSubs.patchValue(correlationId, cacheId, key, value,
                    (Consumer<PatchValueResult>) o -> respondStatus(session, correlationId, ((PatchValueResult) o).getStatus(), cacheId, key, null));
            case GET_CACHE_ENTRY -> {
                if (cacheNearCache != null) {
                    nearGetEntry(session, correlationId, cacheNearCache, cacheSubs, cacheId, key);
                } else {
                    cacheSubs.getCacheEntry(correlationId, cacheId, key,
                            (Consumer<GetCacheEntryResult>) o -> respondEntry(session, correlationId, (GetCacheEntryResult) o));
                }
            }
            case CLEAR_CACHE -> cacheSubs.clearCache(correlationId, cacheId,
                    (Consumer<ClearCacheResult>) o -> respondStatus(session, correlationId, ((ClearCacheResult) o).getStatus(), cacheId));
            case DELETE_CACHE -> cacheSubs.deleteCache(correlationId, cacheId,
                    (Consumer<DeleteCacheResult>) o -> respondStatus(session, correlationId, ((DeleteCacheResult) o).getStatus(), cacheId));
            case REMOVE_CACHE_ENTRY -> cacheSubs.removeCacheEntry(correlationId, cacheId, key,
                    (Consumer<RemoveCacheEntryResult>) o -> respondStatus(session, correlationId, ((RemoveCacheEntryResult) o).getStatus(), cacheId, key, null));
            case CANCEL_CACHE_ITEM_REMOVAL -> cacheSubs.cancelItemRemoval(correlationId, cacheId, key,
                    (Consumer<CancelItemRemovalResult>) o -> respondStatus(session, correlationId, ((CancelItemRemovalResult) o).getStatus(), cacheId, key, null));
            case GET_CACHE_ENTRIES -> {
                if (cacheNearCache != null) {
                    nearGetEntries(session, correlationId, cacheNearCache, cacheSubs, cacheId);
                } else {
                    cacheSubs.getCacheEntries(correlationId, cacheId,
                            (Consumer<GetAllCacheEntriesResult>) o -> streamEntries(session, correlationId, (GetAllCacheEntriesResult) o));
                }
            }
            case GET_CACHE_HASH -> {
                if (cacheNearCache != null) {
                    nearGetHash(session, correlationId, cacheNearCache, cacheSubs, cacheId);
                } else {
                    cacheSubs.getCacheHash(correlationId, cacheId,
                            (Consumer<GetCacheHashResult>) o -> streamHash(session, correlationId, (GetCacheHashResult) o));
                }
            }
            case GET_CACHE_STATS -> cacheSubs.getAllCacheStats(correlationId,
                    (Consumer<CacheStatsResult>) o -> streamStats(session, correlationId, (CacheStatsResult) o));
            case GET_TIMERS -> cacheSubs.getAllTimers(correlationId,
                    (Consumer<AllTimersResult>) o -> streamTimers(session, correlationId, (AllTimersResult) o));

            case CREATE_COUNTER_CACHE -> countersSubs.sendCreateCache(correlationId, cacheId,
                    (Consumer<CreateCacheResult>) o -> respondStatus(session, correlationId, ((CreateCacheResult) o).getStatus(), cacheId));
            case ADD_COUNTER_ENTRY -> countersSubs.addCacheEntry(correlationId, cacheId, key, counterValue, ttl,
                    (Consumer<AddCacheEntryResult>) o -> respondStatus(session, correlationId, ((AddCacheEntryResult) o).getStatus(), cacheId, key, null));
            case GET_COUNTER_ENTRY -> {
                if (countersNearCache != null) {
                    nearGetEntry(session, correlationId, countersNearCache, countersSubs, cacheId, key);
                } else {
                    countersSubs.getCacheEntry(correlationId, cacheId, key,
                            (Consumer<GetCacheEntryResult>) o -> respondEntry(session, correlationId, (GetCacheEntryResult) o));
                }
            }
            case CLEAR_COUNTER_CACHE -> countersSubs.clearCache(correlationId, cacheId,
                    (Consumer<ClearCacheResult>) o -> respondStatus(session, correlationId, ((ClearCacheResult) o).getStatus(), cacheId));
            case DELETE_COUNTER_CACHE -> countersSubs.deleteCache(correlationId, cacheId,
                    (Consumer<DeleteCacheResult>) o -> respondStatus(session, correlationId, ((DeleteCacheResult) o).getStatus(), cacheId));
            case REMOVE_COUNTER_ENTRY -> countersSubs.removeCacheEntry(correlationId, cacheId, key,
                    (Consumer<RemoveCacheEntryResult>) o -> respondStatus(session, correlationId, ((RemoveCacheEntryResult) o).getStatus(), cacheId, key, null));
            case CANCEL_COUNTER_ITEM_REMOVAL -> countersSubs.cancelItemRemoval(correlationId, cacheId, key,
                    (Consumer<CancelItemRemovalResult>) o -> respondStatus(session, correlationId, ((CancelItemRemovalResult) o).getStatus(), cacheId, key, null));
            case GET_COUNTER_ENTRIES -> {
                if (countersNearCache != null) {
                    nearGetEntries(session, correlationId, countersNearCache, countersSubs, cacheId);
                } else {
                    countersSubs.getCacheEntries(correlationId, cacheId,
                            (Consumer<GetAllCacheEntriesResult>) o -> streamEntries(session, correlationId, (GetAllCacheEntriesResult) o));
                }
            }
            case GET_COUNTER_HASH -> {
                if (countersNearCache != null) {
                    nearGetHash(session, correlationId, countersNearCache, countersSubs, cacheId);
                } else {
                    countersSubs.getCacheHash(correlationId, cacheId,
                            (Consumer<GetCacheHashResult>) o -> streamHash(session, correlationId, (GetCacheHashResult) o));
                }
            }
            case GET_COUNTER_STATS -> countersSubs.getAllCacheStats(correlationId,
                    (Consumer<CacheStatsResult>) o -> streamStats(session, correlationId, (CacheStatsResult) o));
            case INCREMENT_COUNTER_ENTRY -> countersSubs.incrementCounter(correlationId, cacheId, key, counterValue, ttl,
                    (Consumer<IncrementCounterResult>) o -> respondCounter(session, correlationId, ((IncrementCounterResult) o).getStatus(), cacheId, key, ((IncrementCounterResult) o).getCounterValue()));
            case DECREMENT_COUNTER_ENTRY -> countersSubs.decrementCounter(correlationId, cacheId, key, counterValue, ttl,
                    (Consumer<DecrementCounterResult>) o -> respondCounter(session, correlationId, ((DecrementCounterResult) o).getStatus(), cacheId, key, ((DecrementCounterResult) o).getCounterValue()));
            case SET_COUNTER_ENTRY -> countersSubs.setCounter(correlationId, cacheId, key, counterValue, ttl,
                    (Consumer<SetCounterResult>) o -> respondCounter(session, correlationId, ((SetCounterResult) o).getStatus(), cacheId, key, ((SetCounterResult) o).getCounterValue()));

            default -> {
                log.warn("Unhandled BIDI op {} on sessionId {}", command.op(), session.sessionId());
                session.send(BidiError.of(correlationId, CacheOperationStatus.ERROR, "Unhandled op " + command.op()));
            }
        }
    }

    private void handleSubscribe(BidiSession session, BidiSubscribe subscribe) {
        final boolean counters = subscribe.counters();
        final boolean sendSnapshot = subscribe.sendSnapshot();
        final String correlationId = requestId(subscribe.correlationId());

        final List<String> cacheIds = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        SubscriptionMode mode = SubscriptionMode.FULL;
        var selectors = subscribe.caches() == null ? List.<BidiSubscribe.CacheSelector>of() : subscribe.caches();
        for (var selector : selectors) {
            cacheIds.add(selector.cacheId());
            var key = selector.key();
            keys.add(key == null || key.isEmpty() ? null : key);
            if (selector.mode() == SubscriptionMode.PATCH) {
                mode = SubscriptionMode.PATCH;
            }
        }

        if (!WebsocketApplication.isReady()) {
            log.warn("Rejecting BIDI subscribe on sessionId {}: backend cache not connected", session.sessionId());
            session.send(BidiError.of(correlationId, CacheOperationStatus.ERROR, "Backend cache not connected"));
            return;
        }

        final CacheSubscriptionRequestPublisher publisher = counters ? countersSubs : cacheSubs;
        final Consumer<Void> failureHandler = ignored ->
                session.send(BidiError.of(correlationId, CacheOperationStatus.ERROR, "Subscription failed"));
        final Runnable ackHandler = () ->
                session.send(BidiSubscribeAck.of(correlationId, cacheIds));
        final Consumer<StreamingUpdate> updateConsumer = update ->
                session.send(BidiStreamUpdate.from(update));

        // A subscription where no selector named a key is a whole-cache subscription. Pass a null key list
        // (rather than a list of nulls) so the shared publisher recognises it as whole-cache and can serve it
        // from the near cache, matching the one-directional routes' expandSubscription semantics.
        final boolean anyKey = keys.stream().anyMatch(Objects::nonNull);
        final List<String> effectiveKeys = anyKey ? keys : null;

        log.info("BIDI subscribe session {}, caches {}, keys {}, mode {}, snapshot {}, counters {}",
                session.sessionId(), cacheIds, keys, mode, sendSnapshot, counters);
        publisher.subscribeToCache(WebsocketApplication.getCache(), failureHandler, ackHandler, cacheIds, effectiveKeys, mode,
                session.sessionId(), correlationId, sendSnapshot, updateConsumer);
    }

    private void handleUnsubscribe(BidiSession session, BidiUnsubscribe unsubscribe) {
        final boolean counters = unsubscribe.counters();
        final String correlationId = requestId(unsubscribe.correlationId());
        final String cacheId = unsubscribe.cacheId();

        final CacheSubscriptionRequestPublisher publisher = counters ? countersSubs : cacheSubs;
        log.info("BIDI unsubscribe session {}, cache {}, counters {}", session.sessionId(), cacheId, counters);
        publisher.unsubscribeSession(WebsocketApplication.getCache(), correlationId, session.sessionId(), cacheId);
    }

    /**
     * Forward a bulk request to the cluster as a single {@link BulkCacheOpsRequest} and stream the
     * per-operation results back as one or more bulk-response batches. A bulk request may mix regular-cache
     * and counter operations; the cluster dispatches each to the right cache manager, so the batch is
     * always routed through the regular-cache publisher (the cluster egress delivers the combined result
     * there, split into end-of-batch-terminated frames).
     */
    private void handleBulk(BidiSession session, BidiBulk bulk) {
        final String correlationId = requestId(bulk.correlationId());
        final var operations = bulk.operations() == null ? List.<com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest>of() : bulk.operations();
        final BulkCacheOpsRequest request = new BulkCacheOpsRequest(correlationId, operations);
        cacheSubs.sendBulkOperationsRequest(correlationId, request,
                (Consumer<BulkCacheOpsResult>) o -> respondBulk(session, correlationId, (BulkCacheOpsResult) o));
    }

    /**
     * Forward a batch of bulk-operation results to the client. The cluster streams the results in one or
     * more batches (mirroring {@code BulkCacheOpsResult}); this fires once per batch and forwards the
     * batch's results together with the {@code endOfBatch} flag so the client can detect completion.
     */
    private void respondBulk(BidiSession session, String correlationId, BulkCacheOpsResult result) {
        final List<CacheOperationResponse> operationResponses = new ArrayList<>();
        for (Object o : result.getOperations()) {
            final CacheOperationResultDetails details = (CacheOperationResultDetails) o;
            final String cacheId = details.getCacheId() == null ? null : String.valueOf(details.getCacheId().value());
            final String key = details.getKey() == null ? null : String.valueOf(details.getKey().value());
            final String value = details.getValue() == null ? null : String.valueOf(details.getValue().value());
            operationResponses.add(new CacheOperationResponse(details.getRequestId(), details.getOperationStatus(), cacheId, key, value));
        }
        session.send(BidiBulkResponse.of(correlationId, operationResponses, result.isEndOfBatch()));
    }

    private void respondStatus(BidiSession session, String correlationId, CacheOperationStatus status, String cacheId) {
        respondStatus(session, correlationId, status, cacheId, null, null);
    }

    private void respondStatus(BidiSession session, String correlationId, CacheOperationStatus status,
                               String cacheId, String key, String value) {
        session.send(BidiCommandResponse.of(correlationId, status, cacheId, key, value));
    }

    private void respondEntry(BidiSession session, String correlationId, GetCacheEntryResult result) {
        final String cacheId = String.valueOf(result.getCacheId().value());
        final String key = result.getEntryKey() == null ? null : String.valueOf(result.getEntryKey().value());
        final String value = result.getEntryValue() == null ? null : String.valueOf(result.getEntryValue().value());
        session.send(BidiCommandResponse.of(correlationId, result.getStatus(), cacheId, key, value));
    }

    private void respondCounter(BidiSession session, String correlationId, CacheOperationStatus status,
                                String cacheId, String key, long counterValue) {
        session.send(BidiCommandResponse.of(correlationId, status, cacheId, key, Long.toString(counterValue)));
    }

    /**
     * Serve a point read from the local near cache, mirroring the HTTP near cache's read semantics: when the
     * cache is warm and the key is present the local value is returned with {@code SUCCESS}; otherwise the
     * cache is primed (idempotently) and {@code UNKNOWN_KEY} is returned. The read never falls through to the
     * cluster, so no HTTP-style read-through happens on this path.
     */
    private void nearGetEntry(BidiSession session, String correlationId, NearCacheManager<Object> near,
                              CacheSubscriptionRequestPublisher publisher, String cacheId, String key) {
        if (near.contains(cacheId)) {
            NearCache<String, Object> local = near.get(cacheId);
            if (local.containsKey(key)) {
                var value = local.get(key);
                session.send(BidiCommandResponse.of(correlationId, CacheOperationStatus.SUCCESS,
                        cacheId, key, value == null ? null : String.valueOf(value)));
                return;
            }
        }
        publisher.nearCache().primeNearCache(WebsocketApplication.getCache(), cacheId);
        session.send(BidiCommandResponse.of(correlationId, CacheOperationStatus.UNKNOWN_KEY, cacheId, key, ""));
    }

    /**
     * Serve a whole-cache read from the local near cache, mirroring the HTTP near cache's read semantics:
     * when the cache is warm its local snapshot is streamed as a single end-of-batch entries frame with
     * {@code SUCCESS}; otherwise the cache is primed (idempotently) and an empty {@code UNKNOWN_CACHE} frame
     * is returned. The read never falls through to the cluster.
     */
    private void nearGetEntries(BidiSession session, String correlationId, NearCacheManager<Object> near,
                                CacheSubscriptionRequestPublisher publisher, String cacheId) {
        if (near.contains(cacheId)) {
            NearCache<String, Object> local = near.get(cacheId);
            final Map<String, String> items = new HashMap<>();
            local.snapshot().forEach((k, v) -> items.put(k, v == null ? null : String.valueOf(v)));
            // Hash the local copy the same way the cluster hashes its cache, so the two are comparable.
            final long hash = ContentHashes.hashOf(items, new NoOpStreamingHasher<>());
            session.send(BidiEntries.of(correlationId, CacheOperationStatus.SUCCESS, cacheId, items, true, hash));
            return;
        }
        publisher.nearCache().primeNearCache(WebsocketApplication.getCache(), cacheId);
        session.send(BidiEntries.of(correlationId, CacheOperationStatus.UNKNOWN_CACHE, cacheId, Map.of(), true, 0L));
    }

    /**
     * Serve a cache content-hash request from the local near cache, hashing its snapshot the same way the
     * cluster hashes its cache so the two are comparable. A miss primes the near cache and replies
     * {@code UNKNOWN_CACHE} rather than reading through to the cluster.
     */
    private void nearGetHash(BidiSession session, String correlationId, NearCacheManager<Object> near,
                             CacheSubscriptionRequestPublisher publisher, String cacheId) {
        if (near.contains(cacheId)) {
            NearCache<String, Object> local = near.get(cacheId);
            final Map<String, String> items = new HashMap<>();
            local.snapshot().forEach((k, v) -> items.put(k, v == null ? null : String.valueOf(v)));
            final long hash = ContentHashes.hashOf(items, new NoOpStreamingHasher<>());
            session.send(BidiHash.of(correlationId, CacheOperationStatus.SUCCESS, cacheId, hash));
            return;
        }
        publisher.nearCache().primeNearCache(WebsocketApplication.getCache(), cacheId);
        session.send(BidiHash.of(correlationId, CacheOperationStatus.UNKNOWN_CACHE, cacheId, 0L));
    }

    /**
     * Forward a cache content-hash result to the client as a single hash frame (mirroring the cluster
     * {@code CacheHashResult}).
     */
    private void streamHash(BidiSession session, String correlationId, GetCacheHashResult result) {
        final String cacheId = String.valueOf(result.getCacheId().value());
        session.send(BidiHash.of(correlationId, result.getStatus(), cacheId, result.getHash()));
    }

    /**
     * Forward a batch of cache/counter entries to the client. The cluster streams entries in one or more
     * batches (mirroring {@code AllCacheEntriesResult}); this fires once per batch and forwards the batch's
     * items together with the {@code endOfBatch} flag so the client can detect completion.
     */
    private void streamEntries(BidiSession session, String correlationId, GetAllCacheEntriesResult result) {
        final String cacheId = String.valueOf(result.getCacheId().value());
        final Map<String, String> items = new HashMap<>();
        result.getValues().forEach((k, v) -> items.put(
                String.valueOf(((Reusable) k).value()),
                v == null ? null : String.valueOf(((Reusable) v).value())));
        session.send(BidiEntries.of(correlationId, result.getStatus(), cacheId, items, result.isEndOfBatch(), result.getHash()));
    }

    /**
     * Forward cache stats to the client. The cluster delivers all stats in a single grouped
     * {@code AllCacheStatsResult} frame, so this is streamed as one end-of-batch stats frame.
     */
    private void streamStats(BidiSession session, String correlationId, CacheStatsResult result) {
        final List<BidiStats.StatEntry> stats = new ArrayList<>();
        for (Object o : result.getStats()) {
            final CacheStats stat = (CacheStats) o;
            stats.add(new BidiStats.StatEntry(
                    String.valueOf(stat.getCacheId().value()),
                    stat.addedCount, stat.removedCount, stat.clearedCount, stat.size));
        }
        session.send(BidiStats.of(correlationId, result.getOperationStatus(), stats, true));
    }

    private void streamTimers(BidiSession session, String correlationId, AllTimersResult result) {
        final List<BidiTimers.TimerEntry> timers = new ArrayList<>();
        for (Object o : result.getTimers()) {
            final TimerDetails timer = (TimerDetails) o;
            timers.add(new BidiTimers.TimerEntry(
                    timer.timerType.name(),
                    String.valueOf(timer.getCacheId().value()),
                    String.valueOf(timer.getKey().value()),
                    timer.deadline));
        }
        session.send(BidiTimers.of(correlationId, result.getOperationStatus(), timers, result.isEndOfBatch()));
    }

    private static String requestId(String correlationId) {
        return (correlationId == null || correlationId.isEmpty()) ? UUID.randomUUID().toString() : correlationId;
    }

    /**
     * A connected client session: the return path for one websocket connection.
     *
     * <p>Sends are asynchronous so a slow client never blocks the cluster egress thread; Netty queues frames
     * and delivers them in submission order. Submission is synchronized because command result callbacks
     * arrive on the cluster egress thread while an inline protocol error may be sent from the websocket
     * receive thread. Frames are serialized through the connection's {@link BidiCodec}.</p>
     */
    private static final class BidiSession {
        private final WebSocket ws;
        private final String sessionId;
        private final BidiCodec codec;
        private final Object sendLock = new Object();
        private final WebSocket.WriteCallback writeCallback;

        BidiSession(WebSocket ws, String sessionId, BidiCodec codec) {
            this.ws = ws;
            this.sessionId = sessionId;
            this.codec = codec;
            this.writeCallback = (socket, cause) -> {
                if (cause != null) {
                    log.warn("Failed to send BIDI frame on sessionId {}: {}", sessionId, cause.getMessage());
                }
            };
        }

        String sessionId() {
            return sessionId;
        }

        void send(BidiServerMessage message) {
            synchronized (sendLock) {
                try {
                    ws.send(codec.encode(message), writeCallback);
                } catch (Exception e) {
                    log.warn("Failed to send BIDI frame on sessionId {}: {}", sessionId, e.getMessage());
                }
            }
        }
    }
}
