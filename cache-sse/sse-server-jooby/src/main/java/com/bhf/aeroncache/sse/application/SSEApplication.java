package com.bhf.aeroncache.sse.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.cache.subscription.NearCacheCoordinator;
import com.bhf.aeroncache.handlers.NoOpClusterSessionEventHandler;
import com.bhf.aeroncache.services.cache.AeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.sse.config.SSEIdleStrategies;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.RingBufferUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.aeron.Aeron;
import io.aeron.cluster.client.EgressListener;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.jooby.*;
import io.jooby.exception.TypeMismatchException;
import io.jooby.handler.Cors;
import io.jooby.handler.CorsHandler;
import io.jooby.jackson.JacksonModule;
import io.jooby.netty.NettyServer;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.opentelemetry.api.trace.Span;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.AgentRunner;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Log4j2
public class SSEApplication extends Jooby {

    @Setter
    private static int DEFAULT_SSE_PORT = 7072;
    private static final String CACHE_API_PREFIX = "/api/sse/v1/cache/";
    private static final String CACHE_MULTI_SUB_API_PREFIX = "/api/sse/v1/caches/";
    private static final String COUNTERS_API_PREFIX = "/api/sse/v1/counter/";
    private static final String COUNTERS_MULTI_SUB_API_PREFIX = "/api/sse/v1/counters/";
    private static final String NEAR_CACHES_API = "/api/v1/near/caches";
    private static final String NEAR_CACHE_API_PREFIX = "/api/v1/near/cache/";
    private static final String NEAR_COUNTERS_CACHES_API = "/api/v1/near/counters-caches";
    private static final String NEAR_COUNTERS_API_PREFIX = "/api/v1/near/counters/";
    private static final String LIVENESS = "/liveness/";
    private static final String READINESS = "/readiness/";
    private static final String GATEWAY_INFO = "/gatewayInfo";
    // Queued cache client agent: inbound SSE subscription work (subscribe/teardown and near cache
    // prime/stop/reads) is handed to the single agent thread as command objects via an executor, and egress
    // responses are decoded on that same thread off a ring buffer, so the subscription services, their
    // observers and the near cache are all touched by one thread and need no cross-thread synchronisation.
    private static final int CACHE_CLIENT_QUEUE_CAPACITY = 64 * 1024;
    private static final int MAX_COMMANDS_PER_CYCLE = 256;
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
    public static final int TERM_SIZE_MULTIPLE = 4;
    private static EgressListener egressListener;
    private static CacheClientExecutor cacheClientExecutor;
    private static ResponseRingBufferSource responseRingBufferSource;
    private static AeronCacheClusterListener client;
    private static CacheSubscriptionRequestPublisher subscriptionService;
    private static CacheSubscriptionRequestPublisher countersSubscriptionService;
    private static NearCacheManager<Object> nearCacheManager;
    private static NearCacheManager<Object> countersNearCacheManager;
    private static boolean nearCacheEnabled;
    private static AeronCache cache;
    private static final AtomicBoolean clusterConnected = new AtomicBoolean(false);
    private static NearCacheReconnectCoordinator coordinator;
    private static final Map<String, ServerSentEmitter> activeEmitters = new ConcurrentHashMap<>();
    private static String tracingServiceName;
    private static AgentRunner agentRunner;
    private static MediaDriver mediaDriver;
    private static final ObjectWriter writer = new ObjectMapper().writer();
    private static boolean CLUSTERED_MODE;
    public static int BOUND_PORT;
    /** The static gateway info payload, built lazily on first request and cached for the process lifetime. */
    private static volatile GatewayInfo gatewayInfo;
    private static PrometheusMeterRegistry metricsRegistry;
    private static WebGatewayMetrics metrics;

    public static void main(final String[] args) {
        BOUND_PORT = startSSEInterface(args, DEFAULT_SSE_PORT);
    }

    public static int startSSEInterface(String[] args, int port) {
        System.out.println("Starting SSE interface");
        initMetrics();
        tracingServiceName = System.getenv("OTEL_SERVICE_NAME");
        nearCacheEnabled = Boolean.parseBoolean(System.getenv().getOrDefault("NEAR_CACHE_ENABLED", "false"));
        System.out.println("Near cache hydration enabled: " + nearCacheEnabled);

        var boundPort = startHTTPServer(args, port);
        setupCacheConnection();
        return boundPort;
    }

    /**
     * Build the Micrometer registry that backs the {@code /prometheus} endpoint. SSE has no metrics
     * surface of its own otherwise, so this gives it JVM/process metrics plus the web gateway
     * subscription and operation metrics, on the same Micrometer path the HTTP and WS interfaces use.
     */
    private static void initMetrics() {
        metricsRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        metricsRegistry.config().commonTags("application", "aeron-cache-sse");
        new ClassLoaderMetrics().bindTo(metricsRegistry);
        new JvmMemoryMetrics().bindTo(metricsRegistry);
        new JvmGcMetrics().bindTo(metricsRegistry);
        new JvmThreadMetrics().bindTo(metricsRegistry);
        new UptimeMetrics().bindTo(metricsRegistry);
        new ProcessorMetrics().bindTo(metricsRegistry);
        metrics = new WebGatewayMetrics(metricsRegistry);
    }

    {
        install(new JacksonModule());
        use(new CorsHandler(new Cors().setOrigin(CorsUtils.getAllowedOrigins("http://localhost:3000",
                "http://localhost:3001",
                "http://localhost:3002",
                "http://localhost:3003",
                "http://localhost:3004",
                "http://localhost:3005"))));
        sse(CACHE_API_PREFIX + "hydrate/{cacheId}", SSEApplication::handleSingleCacheSSEWithHydration);
        sse(CACHE_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", SSEApplication::handleMultiCacheSSEWithHydration);
        sse(CACHE_API_PREFIX + "{cacheId}", SSEApplication::handleSingleCacheSSE);
        sse(CACHE_MULTI_SUB_API_PREFIX + "{cacheIds}", SSEApplication::handleMultiCacheSSE);

        sse(COUNTERS_API_PREFIX + "hydrate/{cacheId}", SSEApplication::handleSingleCountersCacheSSEWithHydration);
        sse(COUNTERS_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", SSEApplication::handleMultiCountersCacheSSEWithHydration);
        sse(COUNTERS_API_PREFIX + "{cacheId}", SSEApplication::handleSingleCountersCacheSSE);
        sse(COUNTERS_MULTI_SUB_API_PREFIX + "{cacheIds}", SSEApplication::handleMultiCountersCacheSSE);

        get(LIVENESS, SSEApplication::handleGetLiveness);
        get(READINESS, SSEApplication::handleGetReadiness);
        get("/prometheus", ctx -> {
            ctx.setResponseType("text/plain; version=0.0.4; charset=utf-8");
            return metricsRegistry.scrape();
        });
        get(GATEWAY_INFO, ctx -> gatewayInfo());

        if (nearCacheEnabled) {
            get(NEAR_CACHES_API, ctx -> onAgentThreadBlocking(() -> handleGetNearCaches(ctx, subscriptionService.nearCache())));
            post(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handlePrimeNearCache(ctx, subscriptionService.nearCache())));
            delete(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handleStopNearCache(ctx, subscriptionService.nearCache())));
            get(NEAR_COUNTERS_CACHES_API, ctx -> onAgentThreadBlocking(() -> handleGetNearCaches(ctx, countersSubscriptionService.nearCache())));
            post(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handlePrimeNearCache(ctx, countersSubscriptionService.nearCache())));
            delete(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handleStopNearCache(ctx, countersSubscriptionService.nearCache())));
        }
    }

    /**
     * List the caches currently kept warm in the given near cache, with their local item counts.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to list.
     * @return the warm cache details as JSON.
     */
    private static Object handleGetNearCaches(Context ctx, NearCacheCoordinator nearCache) {
        log.info("Got request to list warm near caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCache.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCache.nearCacheItemCount(cacheId)));
        }
        return warmCaches;
    }

    /**
     * Stop near caching a cache: drop the internal subscription and remove the local copy. Active client
     * subscriptions are not affected.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to stop caching in.
     * @return the stop result as JSON.
     */
    private static Object handleStopNearCache(Context ctx, NearCacheCoordinator nearCache) {
        var cacheId = ctx.path("cacheId").toString();
        log.info("Got request to stop near caching cacheId {}", cacheId);
        var wasCached = nearCache.stopNearCaching(cache, cacheId);
        return new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS);
    }

    /**
     * Prime a cache in the given near cache: start the internal near cache subscription (requesting a
     * snapshot) so the local copy is warmed up front, before any hydrating client subscription arrives.
     * Idempotent - priming a cache that is already warm succeeds with {@code wasAlreadyWarm=true} and does
     * not re-subscribe.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to prime.
     * @return the prime result as JSON.
     */
    private static Object handlePrimeNearCache(Context ctx, NearCacheCoordinator nearCache) {
        var cacheId = ctx.path("cacheId").toString();
        log.info("Got request to prime near caching cacheId {}", cacheId);
        var primed = nearCache.primeNearCache(cache, cacheId);
        return new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS);
    }

    private static Object handleGetReadiness(Context ctx) {
        if (clusterConnected.get()) {
            return ctx.send(StatusCode.OK);
        } else {
            return ctx.send(StatusCode.SERVICE_UNAVAILABLE);
        }
    }

    // Liveness reflects process health only: answering this probe at all proves the process is up. Backend
    // cluster connectivity is reported separately by readiness, so a backend outage pulls the pod out of the
    // Service rotation (not-ready) without causing kubelet to restart it.
    private static Object handleGetLiveness(Context ctx) {
        return ctx.send(StatusCode.OK);
    }

    /**
     * The static gateway info for this interface, built once from configuration already resolved at startup
     * and cached. Describes the SSE surface, this gateway's mode and its backend connection. Served as JSON
     * by Jooby's Jackson module.
     *
     * @return the gateway info.
     */
    private static GatewayInfo gatewayInfo() {
        var info = gatewayInfo;
        if (info == null) {
            var prefixes = new ArrayList<>(List.of(CACHE_API_PREFIX, CACHE_MULTI_SUB_API_PREFIX,
                    COUNTERS_API_PREFIX, COUNTERS_MULTI_SUB_API_PREFIX));
            var capabilities = new ArrayList<>(List.of("hydrate"));
            if (nearCacheEnabled) {
                prefixes.add(NEAR_CACHE_API_PREFIX);
                prefixes.add(NEAR_COUNTERS_API_PREFIX);
                capabilities.add("nearCache");
            }
            var api = GatewayApiInfo.http(GatewayType.SSE.protocol(), BOUND_PORT, List.copyOf(prefixes), List.copyOf(capabilities));
            info = GatewayInfoFactory.build(GatewayType.SSE, CLUSTERED_MODE, nearCacheEnabled, api);
            gatewayInfo = info;
        }
        return info;
    }

    private static boolean rejectIfBackendDown(ServerSentEmitter emitter) {
        if (!isReady()) {
            log.warn("Rejecting SSE subscription on emitter {}: gateway not ready", emitter.getId());
            emitter.close();
            return true;
        }
        activeEmitters.put(emitter.getId(), emitter);
        emitter.onClose(() -> deregisterEmitter(emitter));
        return false;
    }

    private static void deregisterEmitter(ServerSentEmitter emitter) {
        activeEmitters.remove(emitter.getId());
    }

    /**
     * Raw backend connectivity callback from {@link ReconnectingAeronCache}, on the cluster egress thread.
     * @param connected whether the backend cluster connection is now up.
     */
    private static void onRawConnectionChanged(boolean connected) {
        // Marshal onto the agent thread (this can fire from the bootstrap, agent or Aeron conductor thread) so
        // the near cache clear/re-prime and the ready-flag flip stay single-threaded.
        cacheClientExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
    }

    /**
     * Run inbound SSE work on the single cache client agent thread, so the subscription services and near
     * cache are only ever touched there. The work is fire-and-forget: any cluster response (including the
     * hydration replay) is delivered asynchronously to the SSE emitter from the agent thread, so the request
     * thread does not block.
     *
     * @param task the inbound work to marshal onto the agent thread.
     */
    private static void onAgentThread(Runnable task) {
        cacheClientExecutor.submit(task::run);
    }

    /**
     * Run a near cache management request on the agent thread and block the calling request thread until it
     * completes, so the synchronous HTTP response is produced on the agent thread (where the near cache lives).
     * Mirrors the HTTP gateway's near cache route marshalling.
     *
     * @param task the near cache management work to run on the agent thread.
     * @return the task's result.
     */
    private static Object onAgentThreadBlocking(java.util.function.Supplier<Object> task) {
        var result = new CompletableFuture<Object>();
        cacheClientExecutor.submit(() -> {
            try {
                result.complete(task.get());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        try {
            return result.join();
        } catch (CompletionException e) {
            var cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    /**
     * The near cache reprimers for this gateway (cache and counters), used to seed the reconnect coordinator.
     *
     * @return the near cache reprimers.
     */
    private static List<NearCacheReprimer> nearCacheReprimers() {
        List<NearCacheReprimer> reprimers = new ArrayList<>();
        if (subscriptionService != null) {
            reprimers.add(subscriptionService.nearCache());
        }
        if (countersSubscriptionService != null) {
            reprimers.add(countersSubscriptionService.nearCache());
        }
        return reprimers;
    }

    /**
     * React to a change in readiness.
     *
     * @param ready whether the gateway is ready to serve.
     */
    private static void onReadyChanged(boolean ready) {
        clusterConnected.set(ready);
        if (!ready) {
            disconnectAllEmitters();
        }
    }

    /**
     * Whether the gateway is ready to accept new subscriptions.
     *
     * @return true if ready to serve.
     */
    private static boolean isReady() {
        return clusterConnected.get() && cache != null && cache.isConnected();
    }

    private static void disconnectAllEmitters() {
        log.warn("Backend cache connection lost - disconnecting {} active SSE subscriber(s)", activeEmitters.size());
        for (var emitter : activeEmitters.values()) {
            try {
                emitter.close();
            } catch (Exception e) {
                log.warn("Error closing SSE emitter {} during backend-disconnect sweep", emitter.getId(), e);
            }
        }
        activeEmitters.clear();
    }

    /**
     * Parsed subscription request parameters expanded from the request URI query string.
     *
     * @param cacheIds The caches to subscribe to (parallel to {@code keys}).
     * @param keys     The keys parallel to {@code cacheIds}; a {@code null} entry denotes a whole-cache subscription.
     * @param mode     The subscription mode.
     */
    private record SubscriptionParams(List<String> cacheIds, List<String> keys, SubscriptionMode mode) {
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
    private static SubscriptionParams expandSubscription(Context ctx, List<String> baseCaches, boolean allowPatch) {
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
     * Build a handler that emits a subscription-confirmed ack (a {@code subscribed} SSE event) once the
     * cluster has registered the subscription, so clients know updates will now be delivered.
     *
     * @param emitter   The SSE emitter for the session.
     * @param caches    The caches the subscription covers.
     * @param requestId The request ID.
     * @return the ack handler.
     */
    private static Runnable subscriptionAck(ServerSentEmitter emitter, List<String> caches, String requestId) {
        return () -> {
            try {
                emitter.send(SubscriptionAck.SUBSCRIBED, writer.writeValueAsString(SubscriptionAck.of(caches, requestId)));
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert subscription ack to JSON", e);
            }
        };
    }

    private static void handleSingleCacheSSE(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCache");
        try {
            var cacheId = serverSentEmitter.getContext().path("cacheId").toString();
            var requestId = getRequestId(serverSentEmitter.getContext());
            log.info("Subscription request for cacheId: {} on SSE sessionId: {}", cacheId, serverSentEmitter.getId());

            serverSentEmitter.onClose(() -> {
                log.warn("Closed on " + serverSentEmitter.getId());
                if (CLUSTERED_MODE) {
                    onAgentThread(() -> subscriptionService.handleSSEClosed(cache, requestId, serverSentEmitter.getId()));
                }
                deregisterEmitter(serverSentEmitter);
            });

            serverSentEmitter.keepAlive(60, TimeUnit.DAYS);

            final Consumer<Void> subscriptionFailureHandler = _ ->
                    serverSentEmitter.close();

            final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
                try {
                    final var res = writer.writeValueAsString(cacheUpdateEvent);
                    serverSentEmitter.send("message", res);
                } catch (JsonProcessingException e) {
                    log.error("Error trying to convert cache update event to JSON", e);
                }
            };

            var params = expandSubscription(serverSentEmitter.getContext(), List.of(cacheId), true);
            onAgentThread(() -> subscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                    serverSentEmitter.getId(), requestId, false, consumer));
        } catch (TypeMismatchException e) {
            log.warn("Couldn't parse cacheId correctly, path params: {}", serverSentEmitter.getContext().pathMap());
        }
    }

    private static void handleSingleCountersCacheSSE(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCounter");
        try {
            var cacheId = serverSentEmitter.getContext().path("cacheId").toString();
            var requestId = getRequestId(serverSentEmitter.getContext());
            log.info("Subscription request for counters cacheId: {} on SSE sessionId: {}", cacheId, serverSentEmitter.getId());

            serverSentEmitter.onClose(() -> {
                log.warn("Closed on " + serverSentEmitter.getId());
                if (CLUSTERED_MODE) {
                    onAgentThread(() -> subscriptionService.handleSSEClosed(cache, requestId, serverSentEmitter.getId()));
                }
                deregisterEmitter(serverSentEmitter);
            });

            serverSentEmitter.keepAlive(60, TimeUnit.DAYS);

            final Consumer<Void> subscriptionFailureHandler = _ ->
                    serverSentEmitter.close();

            final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
                try {
                    final var res = writer.writeValueAsString(cacheUpdateEvent);
                    serverSentEmitter.send("message", res);
                } catch (JsonProcessingException e) {
                    log.error("Error trying to convert counters cache update event to JSON", e);
                }
            };

            var params = expandSubscription(serverSentEmitter.getContext(), List.of(cacheId), false);
            onAgentThread(() -> countersSubscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                    serverSentEmitter.getId(), requestId, false, consumer));
        } catch (TypeMismatchException e) {
            log.warn("Couldn't parse cacheId correctly, path params: {}", serverSentEmitter.getContext().pathMap());
        }
    }

    private static void handleSingleCacheSSEWithHydration(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCacheHydrate");
        try {
            var cacheId = serverSentEmitter.getContext().path("cacheId").toString();
            var requestId = getRequestId(serverSentEmitter.getContext());
            log.info("Subscription request for cacheId: {} on SSE sessionId: {}", cacheId, serverSentEmitter.getId());

            serverSentEmitter.onClose(() -> {
                log.warn("Closed on " + serverSentEmitter.getId());
                if (CLUSTERED_MODE) {
                    onAgentThread(() -> subscriptionService.handleSSEClosed(cache, requestId, serverSentEmitter.getId()));
                }
                deregisterEmitter(serverSentEmitter);
            });

            serverSentEmitter.keepAlive(60, TimeUnit.DAYS);

            final Consumer<Void> subscriptionFailureHandler = _ ->
                    serverSentEmitter.close();

            final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
                try {
                    final var res = writer.writeValueAsString(cacheUpdateEvent);
                    serverSentEmitter.send("message", res);
                } catch (JsonProcessingException e) {
                    log.error("Error trying to convert cache update event to JSON", e);
                }
            };

            var params = expandSubscription(serverSentEmitter.getContext(), List.of(cacheId), true);
            onAgentThread(() -> subscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                    serverSentEmitter.getId(), requestId, true, consumer));
        } catch (TypeMismatchException e) {
            log.warn("Couldn't parse cacheId correctly, path params: {}", serverSentEmitter.getContext().pathMap());
        }
    }

    private static void handleSingleCountersCacheSSEWithHydration(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCounterHydrate");
        try {
            var cacheId = serverSentEmitter.getContext().path("cacheId").toString();
            var requestId = getRequestId(serverSentEmitter.getContext());
            log.info("Subscription request for counters cacheId: {} on SSE sessionId: {}", cacheId, serverSentEmitter.getId());

            serverSentEmitter.onClose(() -> {
                log.warn("Closed on " + serverSentEmitter.getId());
                if (CLUSTERED_MODE) {
                    onAgentThread(() -> countersSubscriptionService.handleSSEClosed(cache, requestId, serverSentEmitter.getId()));
                }
                deregisterEmitter(serverSentEmitter);
            });

            serverSentEmitter.keepAlive(60, TimeUnit.DAYS);

            final Consumer<Void> subscriptionFailureHandler = _ ->
                    serverSentEmitter.close();

            final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
                try {
                    final var res = writer.writeValueAsString(cacheUpdateEvent);
                    serverSentEmitter.send("message", res);
                } catch (JsonProcessingException e) {
                    log.error("Error trying to convert counters cache update event to JSON", e);
                }
            };

            var params = expandSubscription(serverSentEmitter.getContext(), List.of(cacheId), false);
            onAgentThread(() -> countersSubscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                    serverSentEmitter.getId(), requestId, true, consumer));
        } catch (TypeMismatchException e) {
            log.warn("Couldn't parse cacheId correctly, path params: {}", serverSentEmitter.getContext().pathMap());
        }
    }


    private static void handleMultiCacheSSE(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCaches");
        var cacheIds = serverSentEmitter.getContext().path("cacheIds").toString();
        log.info("Got cache Ids: "+cacheIds);
        List<String> caches = Arrays.stream(cacheIds.split(",")).toList();

        var requestId = UUID.randomUUID().toString();
        log.info("Subscription request for cacheId: {} on SSE sessionId: {}", caches,
                serverSentEmitter.getId());
        final Consumer<Void> subscriptionFailureHandler = _ ->
                serverSentEmitter.close();

        final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
            try {
                final var res = writer.writeValueAsString(cacheUpdateEvent);
                serverSentEmitter.send("message", res);
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert cache update event to JSON", e);
            }
        };

        var params = expandSubscription(serverSentEmitter.getContext(), caches, true);
        onAgentThread(() -> subscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                serverSentEmitter.getId(), requestId, false, consumer));
    }

    private static void handleMultiCountersCacheSSE(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCounters");
        var cacheIds = serverSentEmitter.getContext().path("cacheIds").toString();
        log.info("Got cache Ids: "+cacheIds);
        List<String> caches = Arrays.stream(cacheIds.split(",")).toList();

        var requestId = UUID.randomUUID().toString();
        log.info("Subscription request for counters cacheId: {} on SSE sessionId: {}", caches,
                serverSentEmitter.getId());
        final Consumer<Void> subscriptionFailureHandler = _ ->
                serverSentEmitter.close();

        final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
            try {
                final var res = writer.writeValueAsString(cacheUpdateEvent);
                serverSentEmitter.send("message", res);
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert counters cache update event to JSON", e);
            }
        };

        var params = expandSubscription(serverSentEmitter.getContext(), caches, false);
        onAgentThread(() -> countersSubscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                serverSentEmitter.getId(), requestId, false, consumer));
    }

    private static void handleMultiCacheSSEWithHydration(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCachesHydrate");
        var cacheIds = serverSentEmitter.getContext().path("cacheIds").toString();
        log.info("Got cache Ids: "+cacheIds);
        List<String> caches = Arrays.stream(cacheIds.split(",")).toList();

        var requestId = UUID.randomUUID().toString();
        log.info("Subscription request for cacheId: {} on SSE sessionId: {}", caches,
                serverSentEmitter.getId());
        final Consumer<Void> subscriptionFailureHandler = _ ->
                serverSentEmitter.close();

        final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
            try {
                final var res = writer.writeValueAsString(cacheUpdateEvent);
                serverSentEmitter.send("message", res);
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert cache update event to JSON", e);
            }
        };

        var params = expandSubscription(serverSentEmitter.getContext(), caches, true);
        onAgentThread(() -> subscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                serverSentEmitter.getId(), requestId, true, consumer));
    }

    private static void handleMultiCountersCacheSSEWithHydration(ServerSentEmitter serverSentEmitter) {
        if (rejectIfBackendDown(serverSentEmitter)) return;
        metrics.recordOperation("subscribeCountersHydrate");
        var cacheIds = serverSentEmitter.getContext().path("cacheIds").toString();
        log.info("Got cache Ids: "+cacheIds);
        List<String> caches = Arrays.stream(cacheIds.split(",")).toList();

        var requestId = UUID.randomUUID().toString();
        log.info("Subscription request for counters cacheId: {} on SSE sessionId: {}", caches,
                serverSentEmitter.getId());
        final Consumer<Void> subscriptionFailureHandler = _ ->
                serverSentEmitter.close();

        final Consumer<CacheUpdateEvent> consumer = cacheUpdateEvent -> {
            try {
                final var res = writer.writeValueAsString(cacheUpdateEvent);
                serverSentEmitter.send("message", res);
            } catch (JsonProcessingException e) {
                log.error("Error trying to convert counters cache update event to JSON", e);
            }
        };

        var params = expandSubscription(serverSentEmitter.getContext(), caches, false);
        onAgentThread(() -> countersSubscriptionService.subscribeToCache(cache, subscriptionFailureHandler, subscriptionAck(serverSentEmitter, params.cacheIds(), requestId), params.cacheIds(), params.keys(), params.mode(),
                serverSentEmitter.getId(), requestId, true, consumer));
    }

    private static void buildUnclusteredConnection(Aeron aeron) {
        final EgressListener egressFragmentListener = egressListener;
        final FragmentHandler egressFragmentHandler = (buffer, offset, length, header)
                -> egressFragmentListener.onMessage(header.sessionId(),
                System.currentTimeMillis(),
                buffer, offset, length, header);

        cache = ResponseChannelCacheConnector.connect(aeron,
                ResponseChannelCacheConnector.requestEndpoint(),
                ResponseChannelCacheConnector.requestStreamId(),
                ResponseChannelCacheConnector.responseControlEndpoint(),
                ResponseChannelCacheConnector.responseStreamId(),
                egressFragmentHandler,
                SSEIdleStrategies.unclusteredIdleStrategy.get(),
                aeron.context().idleStrategy(),
                "AC-Unclustered-requests-listener");

        onRawConnectionChanged(true);
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, egressListener, "SSEClient",
                aeronDirectory, SSEApplication::onRawConnectionChanged);
        reconnectingCache.connect();
        cache = reconnectingCache;
    }

    private static void setupCacheConnection() {
        try {
            var clientFactory = getCacheClientFactory();
            buildQueuedCacheClient(clientFactory);
            connectToCluster();
            wireSubscriptionServices(clientFactory);
            startQueuedAgent();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Build the queued cache client: the inbound command executor, the response ring buffer the agent decodes
     * off its own thread, and the egress listener that copies raw cluster messages onto it. The near cache
     * stores are created here too (when enabled), ready to be wired in once the connection is up.
     */
    private static void buildQueuedCacheClient(CacheClientFactory clientFactory) {
        if (nearCacheEnabled) {
            nearCacheManager = newNearCacheManager();
            countersNearCacheManager = newNearCacheManager();
        }

        cacheClientExecutor = new CacheClientExecutor(CACHE_CLIENT_QUEUE_CAPACITY);
        var responseRingBuffer = RingBufferUtils.buildRingbuffer(
                ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));
        egressListener = new RingBufferAeronCacheClusterListener(new NoOpClusterSessionEventHandler(),
                responseRingBuffer, SSEIdleStrategies.clusterClientAgentIdleStrategy.get());
        client = new AeronCacheClusterListener(clientFactory.getCacheResponseDecoder(), clientFactory.getSchemaDetails(),
                clientFactory.getIndexSupplier(), clientFactory.getKeySupplier(), clientFactory.getValueSupplier());
        client.setCountersCacheResponseDecoder(clientFactory.getCountersResponseDecoder());
        responseRingBufferSource = new ResponseRingBufferSource(responseRingBuffer, client, MAX_RESPONSES_PER_CYCLE);
    }

    /**
     * Resolve the cluster endpoints, await DNS, decide clustered vs unclustered mode and open the backend
     * connection, leaving the live connection in {@link #cache}.
     */
    private static void connectToCluster() {
        var allHosts = System.getenv("CLUSTER_ADDRESSES");
        System.out.println("CLUSTER_ADDRESSES=" + allHosts);

        var egressIP = DNSUtils.getThisHostName();
        var hostArray = allHosts != null ? List.of(allHosts.split(",")) : List.of("localhost");
        var ingressEndpoints = ClusterUtils.ingressEndpoints(hostArray);

        System.out.println("Awaiting DNS Resolution");
        for (int i = 0; i < hostArray.size(); i++) {
            DNSUtils.awaitDnsResolution(hostArray, i);
        }
        System.out.println("DNS Resolution Complete. Building cluster connection now.");

        var cacheMode = System.getenv("CACHE_MODE");
        CLUSTERED_MODE = cacheMode == null || cacheMode.toUpperCase().equals("RAFT");
        System.out.println("Cache mode: " + cacheMode + ", using clustered mode: " + CLUSTERED_MODE);

        var aeronContext = resolveAeronContext();
        if (CLUSTERED_MODE) {
            buildClusterConnection(egressIP, ingressEndpoints, aeronContext.aeronDirectoryName());
        } else {
            buildUnclusteredConnection(Aeron.connect(aeronContext));
        }
    }

    /**
     * Build the Aeron context, launching the embedded media driver unless an external Aeron directory is
     * configured via {@code AERON_DIR}.
     */
    private static Aeron.Context resolveAeronContext() {
        var launchEmbeddedStr = System.getenv("LAUNCH_EMBEDDED");
        var launchEmbedded = launchEmbeddedStr == null || Boolean.parseBoolean(launchEmbeddedStr);
        if (launchEmbedded) {
            mediaDriver = ClusterUtils.launchEmbeddedMediaDriver();
        }

        var aeronContext = new Aeron.Context();
        if (launchEmbedded) {
            aeronContext.aeronDirectoryName(mediaDriver.aeronDirectoryName());
        } else {
            var externalAeronDir = System.getenv("AERON_DIR");
            if (externalAeronDir != null) {
                aeronContext.aeronDirectoryName(externalAeronDir);
            }
        }
        return aeronContext;
    }

    /**
     * Wire the subscription services that run on the agent thread (cache and counters) and their reconnect
     * coordinator. The SSE routes themselves are registered in the Jooby instance initializer.
     */
    private static void wireSubscriptionServices(CacheClientFactory clientFactory) {
        var publisherIdleStrategy = SSEIdleStrategies.clusterMessagePublisherIdleStrategy.get();
        var cacheProtocolPublisher = new ClusterMessagePublisher(cache, publisherIdleStrategy, clientFactory.getCacheRequestEncoder());
        var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, publisherIdleStrategy, clientFactory.getCountersRequestEncoder());

        subscriptionService = new CacheSubscriptionRequestPublisher(cacheProtocolPublisher, nearCacheManager, false);
        countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersProtocolPublisher, countersNearCacheManager, false);
        subscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        countersSubscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        client.setCacheResultsCallbacks(subscriptionService);
        client.setCountersResultsCallbacks(countersSubscriptionService);
        subscriptionService.registerMetrics(metricsRegistry, "cache");
        countersSubscriptionService.registerMetrics(metricsRegistry, "counters");

        coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), SSEApplication::onReadyChanged,
                NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);
    }

    /**
     * Start the single queued cache client agent on its own thread. It drains inbound commands from the
     * executor queue and decodes egress responses off the ring buffer, so one thread owns the subscription
     * services and the near cache.
     */
    private static void startQueuedAgent() {
        var inboundSource = new QueueInboundCacheRequestSource(cacheClientExecutor, MAX_COMMANDS_PER_CYCLE);
        var agent = new QueuedCacheClientAgent(cache, inboundSource, responseRingBufferSource,
                SSEIdleStrategies.clusterClientAgentIdleStrategy.get(), "AeronCache-QueuedCacheClient-Agent", true, true);

        log.info("Using queued cache client agent for SSE service: single-threaded subscription services over an inbound command queue and a response ring buffer");
        agentRunner = new AgentRunner(SSEIdleStrategies.agentRunnerIdleStrategy.get(), new RethrowingErrorHandler(), null, agent);
        AgentRunner.startOnThread(agentRunner);
    }

    private static <V> NearCacheManager<V> newNearCacheManager() {
        // One agent thread owns the near cache, so it is created non-concurrent.
        return ServiceLoader.load(NearCacheManagerFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No NearCacheManagerFactory found."))
                .createNearCacheManager(false);
    }

    private static CacheClientFactory getCacheClientFactory() {
        ServiceLoader<CacheClientFactory> service = ServiceLoader.load(CacheClientFactory.class);
        Optional<CacheClientFactory> first = service.findFirst();

        if (first.isPresent()) {
            return first.get();
        } else {
            throw new IllegalStateException("No CacheClientFactory found.");
        }
    }

    private static int startHTTPServer(String[] args, int port) {
        var serverOptions = new ServerOptions().setPort(port);
        var nettyServer = new NettyServer(serverOptions);
        runApp(args, nettyServer, SSEApplication::new);
        log.info("Launched SSE interface on port {}",serverOptions.getPort());
        return serverOptions.getPort();
    }

    private static String getRequestId(Context ctx) {
        return tracingServiceName != null && ctx != null ? getTraceBasedRequestId(ctx) : UUID.randomUUID().toString();
    }

    /**
     * Use the current span and trace Ids to build a requestId to
     * be sent to the Aeron Cache cluster.
     *
     * @param ctx
     * @return
     */
    private static String getTraceBasedRequestId(Context ctx) {
        var currentSpanId = Span.current().getSpanContext().getSpanId();
        var currentTraceId = Span.current().getSpanContext().getTraceId();
        log.info("Creating requestId using traceID {} and spanID {}", currentTraceId, currentSpanId);
        return currentTraceId + "@" + currentSpanId;
    }

}
