package com.bhf.aeroncache.sse.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.http.responses.CacheDetails;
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
import com.bhf.aeroncache.services.cache.CacheClientAgent;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.RingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cache.impl.RBCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.RBCountersRequestPublisher;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.ClusterClientAgent;
import com.bhf.aeroncache.services.cluster.PreEncodedRingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.services.cluster.impl.RBClusterMessagePublisher;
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
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;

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
    private static final boolean PRE_ENCODE_CACHE_REQUESTS = false;
    // Queued cache client agent: inbound SSE subscription work (subscribe/teardown and near cache
    // prime/stop/reads) is handed to the single agent thread as command objects via an executor, and egress
    // responses are decoded on that same thread off a ring buffer, so the subscription services, their
    // observers and the near cache are all touched by one thread and need no cross-thread synchronisation.
    // TODO(queued-cache-client-agent): default true so the existing SSE integration tests exercise the queued
    // path; revisit before merge whether production should default on (HTTP already does).
    private static final boolean USE_QUEUED_CLIENT_AGENT =
            Boolean.parseBoolean(System.getProperty("USE_QUEUED_CLIENT_AGENT",
                    System.getenv().getOrDefault("USE_QUEUED_CLIENT_AGENT", "true")));
    /** The queued cache client agent is active, so a single thread owns every observer and near-cache access. */
    private static final boolean QUEUED_AGENT = USE_QUEUED_CLIENT_AGENT && !PRE_ENCODE_CACHE_REQUESTS;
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
        nearCacheManager = nearCacheEnabled ? newNearCacheManager(!QUEUED_AGENT) : null;
        countersNearCacheManager = nearCacheEnabled ? newNearCacheManager(!QUEUED_AGENT) : null;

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
        if (cacheClientExecutor != null) {
            // Queued agent: the near cache clear/re-prime and the ready-flag flip must run on the single agent
            // thread. This callback can fire on the bootstrap thread (initial connect), the agent thread
            // (reconnect during pollEgress/keepAlive) or an Aeron conductor thread (error-driven disconnect),
            // so marshal it onto the agent. The initial connect's command simply queues and runs on the agent's
            // first cycle, by which point the coordinator and cache are wired.
            cacheClientExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
            return;
        }
        coordinator.onConnectionChanged(cache, connected);
    }

    /**
     * Run inbound SSE work on the single cache client agent thread when the queued agent is active, so the
     * subscription services and near cache are only ever touched there. The work is fire-and-forget: any
     * cluster response (including the hydration replay) is delivered asynchronously to the SSE emitter from the
     * agent thread, so the request thread does not block. Without the queued agent the work runs inline.
     *
     * @param task the inbound work to marshal onto the agent thread.
     */
    private static void onAgentThread(Runnable task) {
        if (cacheClientExecutor != null) {
            cacheClientExecutor.submit(task::run);
        } else {
            task.run();
        }
    }

    /**
     * Run a near cache management request on the agent thread and block the calling request thread until it
     * completes, so the synchronous HTTP response is produced on the agent thread (where the near cache lives).
     * Without the queued agent the work runs inline. Mirrors the HTTP gateway's near cache route marshalling.
     *
     * @param task the near cache management work to run on the agent thread.
     * @return the task's result.
     */
    private static Object onAgentThreadBlocking(java.util.function.Supplier<Object> task) {
        if (cacheClientExecutor == null) {
            return task.get();
        }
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
            ManyToOneRingBuffer rb = RingBufferUtils.buildRingbuffer(ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));
            System.out.println("Starting AeronCache Cluster Interface");

            CacheClientFactory clientFactory = getCacheClientFactory();
            var cacheRequestEncoder = clientFactory.getCacheRequestEncoder();
            var responseDecoder = clientFactory.getCacheResponseDecoder();
            var schemaDetailsProvider = clientFactory.getSchemaDetails();
            var indexSupplier = clientFactory.getIndexSupplier();
            var keySupplier = clientFactory.getKeySupplier();
            var valueSupplier = clientFactory.getValueSupplier();
            var countersResponseDecoder = clientFactory.getCountersResponseDecoder();
            var countersRequestEncoder = clientFactory.getCountersRequestEncoder();

            final boolean queuedAgent = QUEUED_AGENT;

            if (queuedAgent) {
                // Inbound SSE work is handed to the agent as command objects via the executor; egress responses
                // are copied onto a ring buffer the agent decodes. The subscription services publish directly to
                // the cluster on the agent thread, so they (and the coordinator) are wired after the connection
                // is up (see the queued agent block below).
                cacheClientExecutor = new CacheClientExecutor(CACHE_CLIENT_QUEUE_CAPACITY);
                final ManyToOneRingBuffer responseRb = RingBufferUtils.buildRingbuffer(
                        ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));
                egressListener = new RingBufferAeronCacheClusterListener(new NoOpClusterSessionEventHandler(),
                        responseRb, SSEIdleStrategies.clusterClientAgentIdleStrategy.get());
                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                responseRingBufferSource = new ResponseRingBufferSource(responseRb, client, MAX_RESPONSES_PER_CYCLE);
            } else {
                if (PRE_ENCODE_CACHE_REQUESTS) {
                    // We encode the SBE messages before dropping them onto an Agrona RB for
                    // sending directly to the cluster
                    var requestPublisher = new RBClusterMessagePublisher(cache, rb,
                            SSEIdleStrategies.clusterMessagePublisherIdleStrategy.get(), cacheRequestEncoder);
                    subscriptionService = new CacheSubscriptionRequestPublisher(requestPublisher, nearCacheManager);
                } else {
                    // Drop normalised cache requests onto an Agrona RB for encoding
                    // to SBE on the Agent thread
                    CacheRequestPublisher rbPublisher = new RBCacheRequestPublisher(rb);
                    subscriptionService = new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager);

                    CacheRequestPublisher<String, String, Long> countersRbPublisher = new RBCountersRequestPublisher(rb);
                    countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersRbPublisher, countersNearCacheManager);
                }

                subscriptionService.registerMetrics(metricsRegistry, "cache");
                if (countersSubscriptionService != null) {
                    countersSubscriptionService.registerMetrics(metricsRegistry, "counters");
                }

                coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), SSEApplication::onReadyChanged,
                        NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);

                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                client.setCacheResultsCallbacks(subscriptionService);
                client.setCountersResultsCallbacks(countersSubscriptionService);
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                egressListener = client;
            }

            var allHosts = System.getenv("CLUSTER_ADDRESSES");
            System.out.println("CLUSTER_ADDRESSES=" + allHosts);

            var egressIP = DNSUtils.getThisHostName();
            var hostArray = allHosts!=null ? List.of(allHosts.split(",")) : List.of("localhost");
            var ingressEndpoints = ClusterUtils.ingressEndpoints(hostArray);

            System.out.println("Awaiting DNS Resolution");
            for (int i = 0; i < hostArray.size(); i++) {
                DNSUtils.awaitDnsResolution(hostArray, i);
            }

            System.out.println("DNS Resolution Complete. Building cluster connection now.");
            var launchEmbeddedStr = System.getenv("LAUNCH_EMBEDDED");
            boolean launchEmbedded = launchEmbeddedStr == null || Boolean.parseBoolean(launchEmbeddedStr);
            if (launchEmbedded) {
                mediaDriver = ClusterUtils.launchEmbeddedMediaDriver();
            }

            final Aeron.Context aeronCtx = new Aeron.Context();
            if (launchEmbedded) {
                aeronCtx.aeronDirectoryName(mediaDriver.aeronDirectoryName());
            } else {
                String externalAeronDir = System.getenv("AERON_DIR");
                if (externalAeronDir != null) {
                    aeronCtx.aeronDirectoryName(externalAeronDir);
                }
            }

            var cacheMode = System.getenv("CACHE_MODE");
            CLUSTERED_MODE = cacheMode == null || cacheMode.toUpperCase().equals("RAFT");

            System.out.println("Cache mode: " + cacheMode + ", using clustered mode: " + CLUSTERED_MODE);

            if (CLUSTERED_MODE) {
                buildClusterConnection(egressIP, ingressEndpoints, aeronCtx.aeronDirectoryName());
            } else {
                final Aeron aeron = Aeron.connect(aeronCtx);
                buildUnclusteredConnection(aeron);
            }

            System.out.println("Building cluster agent for SSE service");
            var clusterClientAgentIdleStrategy = SSEIdleStrategies.clusterClientAgentIdleStrategy.get();
            var clusterMessagePublisherIdleStrategy = SSEIdleStrategies.clusterMessagePublisherIdleStrategy.get();

            var cacheProtocolPublisher = new ClusterMessagePublisher(cache, clusterMessagePublisherIdleStrategy, cacheRequestEncoder);
            var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, clusterMessagePublisherIdleStrategy, countersRequestEncoder);

            final org.agrona.concurrent.Agent agent;
            if (queuedAgent) {
                // The subscription services publish directly to the cluster on the agent thread. Every inbound
                // SSE operation (subscribe/teardown and near prime/stop/reads) is marshalled onto the agent via
                // the executor (see onAgentThread), and the near-cache update stream is decoded on the agent, so
                // the subscription services, their observers and the near cache are single-threaded. Hydration
                // replay is re-submitted to the agent in bounded chunks (setTaskRunner) so one large replay
                // cannot head-of-line-block live dispatch or decode.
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

                log.info("Using queued cache client agent for SSE service: single-threaded subscription services over an inbound command queue and a response ring buffer");
                agent = new QueuedCacheClientAgent(cache,
                        new QueueInboundCacheRequestSource(cacheClientExecutor, MAX_COMMANDS_PER_CYCLE),
                        responseRingBufferSource, clusterClientAgentIdleStrategy,
                        "AeronCache-QueuedCacheClient-Agent", true, true);
            } else {
                agent = PRE_ENCODE_CACHE_REQUESTS ?
                        new ClusterClientAgent(cache, new PreEncodedRingBufferInboundCacheRequestSource(rb, cache),
                                clusterClientAgentIdleStrategy, "AeronCache-CacheClient-Agent", true, true) :
                        new CacheClientAgent(cache, new RingBufferInboundCacheRequestSource(rb, cacheProtocolPublisher, countersProtocolPublisher),
                                clusterClientAgentIdleStrategy, "AeronCache-CacheClient-Agent", true, true);
            }

            var errorHandler = new RethrowingErrorHandler();
            var errorCounter = (org.agrona.concurrent.status.AtomicCounter) null;
            final IdleStrategy agentRunnerIdleStrategy = SSEIdleStrategies.agentRunnerIdleStrategy.get();
            agentRunner = new AgentRunner(agentRunnerIdleStrategy, errorHandler, errorCounter, agent);
            AgentRunner.startOnThread(agentRunner);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static <V> NearCacheManager<V> newNearCacheManager(boolean concurrent) {
        return ServiceLoader.load(NearCacheManagerFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No NearCacheManagerFactory found."))
                .createNearCacheManager(concurrent);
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
