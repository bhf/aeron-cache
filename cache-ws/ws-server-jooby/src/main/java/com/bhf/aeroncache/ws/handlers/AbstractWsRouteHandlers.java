package com.bhf.aeroncache.ws.handlers;

import com.bhf.aeroncache.encoding.StreamCodec;
import com.bhf.aeroncache.encoding.StreamCodecs;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.ws.application.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.ws.application.WebsocketApplication;
import io.jooby.Context;
import io.jooby.Server;
import io.jooby.WebSocket;
import io.jooby.WebSocketCloseStatus;
import io.jooby.WebSocketConfigurer;
import io.jooby.exception.TypeMismatchException;
import io.opentelemetry.api.trace.Span;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Shared websocket subscription wiring for a single cache flavour (regular caches or counters).
 *
 * <p>Concrete subclasses bind the handler to a specific {@link CacheSubscriptionRequestPublisher}, decide
 * whether patch mode is permitted for the flavour, and provide a label used in logging and error messages.</p>
 */
@Log4j2
public abstract class AbstractWsRouteHandlers {

    /** The session id is generated on connect and carried on the websocket as this attribute. */
    static final String SESSION_ID = "sessionId";

    // The streaming edge only ever pushes the two frames the StreamCodec covers; the implementation (dsl-json by
    // default, or jackson) is chosen once from STREAM_JSON_IMPL for the allocation A/B.
    private static final StreamCodec CODEC = StreamCodecs.fromEnv();
    // One instance, as an update only reuses its encoding for the same encoder
    private static final Function<StreamingUpdate, byte[]> UPDATE_ENCODER = CODEC::encode;

    protected final CacheSubscriptionRequestPublisher subscriptionService;
    protected final boolean allowPatch;
    protected final String entityLabel;
    protected final WebGatewayMetrics metrics;
    protected final String subscribeOp;

    protected AbstractWsRouteHandlers(CacheSubscriptionRequestPublisher subscriptionService, boolean allowPatch, String entityLabel,
                                      WebGatewayMetrics metrics, String subscribeOp) {
        this.subscriptionService = subscriptionService;
        this.allowPatch = allowPatch;
        this.entityLabel = entityLabel;
        this.metrics = metrics;
        this.subscribeOp = subscribeOp;
    }

    /**
     * Configure a websocket for subscriptions to a single cache.
     *
     * @param configurer The websocket configurer.
     */
    public void handleSingleCacheWs(WebSocketConfigurer configurer) {
        configureWs(configurer, (ws, hydrate) -> onSingleCacheConnect(ws, false));
    }

    /**
     * Configure a websocket for subscriptions to a single cache with hydration.
     *
     * @param configurer The websocket configurer.
     */
    public void handleSingleCacheWsWithHydration(WebSocketConfigurer configurer) {
        configureWs(configurer, (ws, hydrate) -> onSingleCacheConnect(ws, true));
    }

    /**
     * Configure a websocket for subscriptions to multiple caches.
     *
     * @param configurer The websocket configurer.
     */
    public void handleMultiCacheWs(WebSocketConfigurer configurer) {
        configureWs(configurer, (ws, hydrate) -> onMultiCacheConnect(ws, false));
    }

    /**
     * Configure a websocket for subscriptions to multiple caches with hydration.
     *
     * @param configurer The websocket configurer.
     */
    public void handleMultiCacheWsWithHydration(WebSocketConfigurer configurer) {
        configureWs(configurer, (ws, hydrate) -> onMultiCacheConnect(ws, true));
    }

    @FunctionalInterface
    private interface ConnectHandler {
        void onConnect(WebSocket ws, boolean hydrate);
    }

    private void configureWs(WebSocketConfigurer configurer, ConnectHandler onConnect) {
        configurer.onConnect(ws -> {
            var sessionId = UUID.randomUUID().toString();
            ws.attribute(SESSION_ID, sessionId);
            WebsocketApplication.registerSession(sessionId, ws);
            onConnect.onConnect(ws, false);
        });
        configurer.onClose((ws, status) -> {
            WebsocketApplication.deregisterSession(sessionId(ws));
            onWsClose(ws);
        });
        configurer.onError(this::onWsError);
        configurer.onMessage(this::onWsMessage);
    }

    private void onSingleCacheConnect(WebSocket ws, boolean hydrate) {
        try {
            var cacheId = ws.getContext().path("cacheId").value();
            log.info("Subscription request{} for {} cacheId: {} on ws sessionId: {}",
                    hydrate ? " with hydration" : "", entityLabel, cacheId, sessionId(ws));
            subscribe(ws, List.of(cacheId), hydrate);
        } catch (TypeMismatchException e) {
            onParseError(ws);
        }
    }

    private void onMultiCacheConnect(WebSocket ws, boolean hydrate) {
        try {
            var cacheIds = ws.getContext().path("cacheIds").value();
            List<String> caches = Arrays.stream(cacheIds.split(",")).toList();
            log.info("Subscription request{} for {} cacheId: {} on ws sessionId: {}",
                    hydrate ? " with hydration" : "", entityLabel, caches, sessionId(ws));
            subscribe(ws, caches, hydrate);
        } catch (TypeMismatchException e) {
            onParseError(ws);
        }
    }

    private void subscribe(WebSocket ws, List<String> caches, boolean hydrate) {
        if (!WebsocketApplication.isReady()) {
            log.warn("Rejecting {} subscription on ws sessionId {}: backend cache not connected", entityLabel, sessionId(ws));
            ws.close(WebSocketCloseStatus.SERVICE_OVERLOAD);
            return;
        }
        metrics.recordOperation(hydrate ? subscribeOp + "Hydrate" : subscribeOp);
        var requestId = getRequestId(ws.getContext());
        final Consumer<Void> subscriptionFailureHandler = _ ->
                ws.close(WebSocketCloseStatus.SERVER_ERROR);
        final var cluster = WebsocketApplication.getCache();
        final var socket = new SubscriberSocket(ws, () -> WebsocketApplication.onAgentThread(
                () -> subscriptionService.handleWsClosed(cluster, requestId, sessionId(ws))));
        final Runnable subscriptionAckHandler = () -> {
            if (socket.isOpen()) {
                sendAck(ws, SubscriptionAck.of(caches, requestId));
            }
        };
        var params = expandSubscription(ws.getContext(), caches, allowPatch);

        Consumer<StreamingUpdate> asyncSend = update -> {
            if (socket.isOpen()) {
                sendUpdate(ws, update);
            }
        };

        // Marshal the subscription registration and its hydration replay onto the single agent thread (when the
        // queued agent is active) so the subscription services and near cache stay single-threaded. The
        // requestId is computed above, on this request thread, so the tracing span is still in context.
        WebsocketApplication.onAgentThread(() -> subscriptionService.subscribeToCache(cluster, subscriptionFailureHandler,
                subscriptionAckHandler, params.cacheIds(), params.keys(), params.mode(),
                sessionId(ws), requestId, hydrate, asyncSend));
    }

    /**
     * Serialize and asynchronously send a streamed update. The {@link StreamingUpdate} flyweight memoizes its
     * encoding, so one mutation fanned out to many subscribers is serialized once rather than once per send. Sends
     * are asynchronous so a slow client never blocks the agent thread; Netty queues frames and delivers them in
     * submission order, and owns the byte array, so reusing the flyweight for the next subscriber is safe.
     *
     * @param ws     the websocket to send on.
     * @param update the update to serialize and send.
     */
    private static void sendUpdate(WebSocket ws, StreamingUpdate update) {
        try {
            send(ws, update.encoded(UPDATE_ENCODER));
        } catch (Exception e) {
            log.warn("Failed to encode frame for ws sessionId {}", sessionId(ws), e);
        }
    }

    /** Serialize and asynchronously send the once-per-subscription acknowledgement frame. */
    private static void sendAck(WebSocket ws, SubscriptionAck ack) {
        try {
            send(ws, CODEC.encode(ack));
        } catch (Exception e) {
            log.warn("Failed to encode ack for ws sessionId {}", sessionId(ws), e);
        }
    }

    private static void send(WebSocket ws, byte[] bytes) {
        ws.send(bytes, (socket, cause) -> {
            if (cause == null) {
                return;
            }
            if (Server.connectionLost(cause)) {
                log.debug("Connection lost with a frame unsent on ws sessionId {}", socket.<String>attribute(SESSION_ID));
            } else {
                log.warn("Async send failed for ws sessionId {}", socket.attribute(SESSION_ID), cause);
            }
        });
    }

    private void onParseError(WebSocket ws) {
        WebsocketApplication.statsTracker.getTotalErrors().incrementAndGet();
        log.warn("Couldn't parse cacheId correctly, path params: {}", ws.getContext().pathMap());
        ws.close(WebSocketCloseStatus.PROTOCOL_ERROR);
    }

    private void onWsMessage(WebSocket ws, io.jooby.WebSocketMessage message) {
        log.warn("Received message from websocket sessionId: {}, message: {}", sessionId(ws), message.value());
    }

    private void onWsError(WebSocket ws, Throwable cause) {
        if (Server.connectionLost(cause)) {
            // An ordinary disconnect, so not worth a stack trace.
            log.info("Websocket connection lost on sessionId: {}: {}", sessionId(ws), cause.toString());
        } else {
            log.warn("Got websocket error on sessionId {}", sessionId(ws), cause);
        }
        final var cluster = WebsocketApplication.getCache();
        final var requestId = getRequestId(ws.getContext());
        final var sessionId = sessionId(ws);
        WebsocketApplication.onAgentThread(() -> subscriptionService.handleWsError(cluster, requestId, sessionId));
    }

    private void onWsClose(WebSocket ws) {
        log.info("Websocket closed for sessionId: {}", sessionId(ws));

        final var cluster = WebsocketApplication.getCache();
        final var requestId = getRequestId(ws.getContext());
        final var sessionId = sessionId(ws);
        WebsocketApplication.onAgentThread(() -> subscriptionService.handleWsClosed(cluster, requestId, sessionId));
    }

    /**
     * The session id generated for this websocket on connect.
     *
     * @param ws the websocket.
     * @return the session id.
     */
    static String sessionId(WebSocket ws) {
        return ws.attribute(SESSION_ID);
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
     * @param ctx        The websocket upgrade context.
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
        return WebsocketApplication.tracingServiceName != null && ctx != null ? getTraceBasedRequestId(ctx) : UUID.randomUUID().toString();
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
