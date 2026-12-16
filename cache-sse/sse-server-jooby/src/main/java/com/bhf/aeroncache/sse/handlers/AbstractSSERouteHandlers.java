package com.bhf.aeroncache.sse.handlers;

import com.bhf.aeroncache.encoding.CacheUpdateEventEncoder;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.sse.application.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.sse.application.SSEApplication;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.jooby.Context;
import io.jooby.ServerSentEmitter;
import io.jooby.ServerSentMessage;
import io.jooby.exception.TypeMismatchException;
import io.opentelemetry.api.trace.Span;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Shared SSE subscription wiring for a single cache flavour (regular caches or counters).
 *
 * <p>Concrete subclasses bind the handler to a specific {@link CacheSubscriptionRequestPublisher}, decide
 * whether patch mode is permitted for the flavour, provide a label used in logging, and name the operation
 * metrics recorded for the single- and multi-cache routes.</p>
 */
@Log4j2
public abstract class AbstractSSERouteHandlers {

    // The hot per-event push path streams the update straight to JSON bytes (no databinding); the
    // once-per-subscription ack still databinds via the writer. Both are byte-for-byte what Jackson produced.
    private static final CacheUpdateEventEncoder eventEncoder = new CacheUpdateEventEncoder(new ObjectMapper());
    private static final ObjectWriter writer = new ObjectMapper().writer();

    protected final CacheSubscriptionRequestPublisher subscriptionService;
    protected final boolean allowPatch;
    protected final String entityLabel;
    protected final WebGatewayMetrics metrics;
    protected final String subscribeSingleOp;
    protected final String subscribeMultiOp;

    protected AbstractSSERouteHandlers(CacheSubscriptionRequestPublisher subscriptionService, boolean allowPatch,
                                       String entityLabel, WebGatewayMetrics metrics, String subscribeSingleOp,
                                       String subscribeMultiOp) {
        this.subscriptionService = subscriptionService;
        this.allowPatch = allowPatch;
        this.entityLabel = entityLabel;
        this.metrics = metrics;
        this.subscribeSingleOp = subscribeSingleOp;
        this.subscribeMultiOp = subscribeMultiOp;
    }

    /**
     * Subscribe to a single cache.
     *
     * @param emitter The SSE emitter for the session.
     */
    public void handleSingleCacheSSE(ServerSentEmitter emitter) {
        onSingleCacheConnect(emitter, false);
    }

    /**
     * Subscribe to a single cache, replaying the current contents first.
     *
     * @param emitter The SSE emitter for the session.
     */
    public void handleSingleCacheSSEWithHydration(ServerSentEmitter emitter) {
        onSingleCacheConnect(emitter, true);
    }

    /**
     * Subscribe to multiple caches.
     *
     * @param emitter The SSE emitter for the session.
     */
    public void handleMultiCacheSSE(ServerSentEmitter emitter) {
        onMultiCacheConnect(emitter, false);
    }

    /**
     * Subscribe to multiple caches, replaying the current contents first.
     *
     * @param emitter The SSE emitter for the session.
     */
    public void handleMultiCacheSSEWithHydration(ServerSentEmitter emitter) {
        onMultiCacheConnect(emitter, true);
    }

    private void onSingleCacheConnect(ServerSentEmitter emitter, boolean hydrate) {
        if (SSEApplication.rejectIfBackendDown(emitter)) {
            return;
        }
        metrics.recordOperation(hydrate ? subscribeSingleOp + "Hydrate" : subscribeSingleOp);
        try {
            var cacheId = emitter.getContext().path("cacheId").toString();
            var requestId = getRequestId(emitter.getContext());
            log.info("Subscription request{} for {} cacheId: {} on SSE sessionId: {}",
                    hydrate ? " with hydration" : "", entityLabel, cacheId, emitter.getId());

            emitter.onClose(() -> {
                log.warn("Closed on " + emitter.getId());
                if (SSEApplication.isClusteredMode()) {
                    SSEApplication.onAgentThread(() ->
                            subscriptionService.handleSSEClosed(SSEApplication.getCache(), requestId, emitter.getId()));
                }
                SSEApplication.deregisterEmitter(emitter);
            });

            emitter.keepAlive(60, TimeUnit.DAYS);

            subscribe(emitter, List.of(cacheId), requestId, hydrate);
        } catch (TypeMismatchException e) {
            log.warn("Couldn't parse cacheId correctly, path params: {}", emitter.getContext().pathMap());
        }
    }

    private void onMultiCacheConnect(ServerSentEmitter emitter, boolean hydrate) {
        if (SSEApplication.rejectIfBackendDown(emitter)) {
            return;
        }
        metrics.recordOperation(hydrate ? subscribeMultiOp + "Hydrate" : subscribeMultiOp);
        var cacheIds = emitter.getContext().path("cacheIds").toString();
        log.info("Got cache Ids: " + cacheIds);
        List<String> caches = Arrays.stream(cacheIds.split(",")).toList();

        var requestId = UUID.randomUUID().toString();
        log.info("Subscription request{} for {} cacheId: {} on SSE sessionId: {}",
                hydrate ? " with hydration" : "", entityLabel, caches, emitter.getId());

        subscribe(emitter, caches, requestId, hydrate);
    }

    private void subscribe(ServerSentEmitter emitter, List<String> caches, String requestId, boolean hydrate) {
        final Consumer<Void> subscriptionFailureHandler = _ -> emitter.close();

        final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
            try {
                emitter.send(new ServerSentMessage(eventEncoder.encode(cacheUpdateEvent)).setEvent("message"));
            } catch (IOException e) {
                log.error("Error trying to convert {} update event to JSON", entityLabel, e);
            }
        };

        // Marshal the subscription registration and its hydration replay onto the single agent thread so the
        // subscription services and near cache stay single-threaded. The requestId is computed on the request
        // thread, so the tracing span is still in context.
        final var cluster = SSEApplication.getCache();
        var params = expandSubscription(emitter.getContext(), caches, allowPatch);
        SSEApplication.onAgentThread(() -> subscriptionService.subscribeToCache(cluster, subscriptionFailureHandler,
                subscriptionAck(emitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(),
                params.mode(), emitter.getId(), requestId, hydrate, consumer));
    }

    /**
     * Build a handler that emits a subscription-confirmed ack (a {@code subscribed} SSE event) once the
     * cluster has registered the subscription, so clients know updates will now be delivered.
     *
     * @param emitter   The SSE emitter for the session.
     * @param caches    The caches the subscription covers.
     * @param requestId The request ID.
     * @return the ack handler.
     */
    private Runnable subscriptionAck(ServerSentEmitter emitter, List<String> caches, String requestId) {
        return () -> {
            try {
                emitter.send(new ServerSentMessage(writer.writeValueAsBytes(SubscriptionAck.of(caches, requestId)))
                        .setEvent(SubscriptionAck.SUBSCRIBED));
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert subscription ack to JSON", e);
            }
        };
    }

    /**
     * Parsed subscription request parameters expanded from the request URI query string.
     *
     * @param cacheIds The caches to subscribe to (parallel to {@code keys}).
     * @param keys     The keys parallel to {@code cacheIds}; a {@code null} entry denotes a whole-cache subscription.
     * @param mode     The subscription mode.
     */
    protected record SubscriptionParams(List<String> cacheIds, List<String> keys, SubscriptionMode mode) {
    }

    /**
     * Expand the optional {@code keys} and {@code mode} query parameters into parallel cacheId/key lists.
     *
     * <p>{@code ?mode=patch} selects patch mode (default is full). {@code ?keys=} is a comma-separated list of
     * tokens, where a token of the form {@code cacheId:key} targets a specific cache and a bare {@code key} token
     * applies to every cache in the route. When {@code keys} is absent the behaviour is a whole-cache subscription.</p>
     *
     * @param ctx        The request context.
     * @param baseCaches The caches identified from the request path.
     * @param allowPatch Whether patch mode is permitted for this route (patch is cache-only, not for counters).
     * @return The expanded subscription parameters.
     */
    protected static SubscriptionParams expandSubscription(Context ctx, List<String> baseCaches, boolean allowPatch) {
        var modeParam = ctx.query("mode").valueOrNull();
        var mode = (allowPatch && "patch".equalsIgnoreCase(modeParam)) ? SubscriptionMode.PATCH : SubscriptionMode.FULL;

        var keysParam = ctx.query("keys").valueOrNull();
        if (keysParam == null || keysParam.isBlank()) {
            return new SubscriptionParams(baseCaches, null, mode);
        }

        Map<String, LinkedHashSet<String>> keysByCache = new LinkedHashMap<>();
        for (var token : keysParam.split(",")) {
            var trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            var sep = trimmed.indexOf(':');
            if (sep >= 0) {
                var cacheId = trimmed.substring(0, sep);
                var key = trimmed.substring(sep + 1);
                if (!key.isEmpty()) {
                    keysByCache.computeIfAbsent(cacheId, x -> new LinkedHashSet<>()).add(key);
                }
            } else {
                for (var cacheId : baseCaches) {
                    keysByCache.computeIfAbsent(cacheId, x -> new LinkedHashSet<>()).add(trimmed);
                }
            }
        }

        List<String> cacheIds = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (var cacheId : baseCaches) {
            var keySet = keysByCache.get(cacheId);
            if (keySet == null || keySet.isEmpty()) {
                cacheIds.add(cacheId);
                keys.add(null);
            } else {
                for (var key : keySet) {
                    cacheIds.add(cacheId);
                    keys.add(key);
                }
            }
        }
        return new SubscriptionParams(cacheIds, keys, mode);
    }

    /**
     * Build the requestId based on whether tracing is enabled.
     *
     * @param ctx The Context.
     * @return A requestId
     */
    protected static String getRequestId(Context ctx) {
        return SSEApplication.tracingServiceName != null && ctx != null ? getTraceBasedRequestId(ctx) : UUID.randomUUID().toString();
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
        log.info("Creating requestId using traceID {} and spanID {}", currentTraceId, currentSpanId);
        return currentTraceId + "@" + currentSpanId;
    }
}
