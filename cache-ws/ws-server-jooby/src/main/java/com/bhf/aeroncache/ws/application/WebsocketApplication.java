package com.bhf.aeroncache.ws.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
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
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.RingBufferUtils;
import com.bhf.aeroncache.utils.SupplierUtils;
import com.bhf.aeroncache.ws.config.WsIdleStrategies;
import com.bhf.aeroncache.ws.bidi.BidiWsRouteHandler;
import com.bhf.aeroncache.ws.handlers.CacheWsRouteHandlers;
import com.bhf.aeroncache.ws.handlers.CountersWsRouteHandlers;
import io.aeron.Aeron;
import io.aeron.cluster.client.EgressListener;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.jooby.Context;
import io.jooby.Jooby;
import io.jooby.ServerOptions;
import io.jooby.StatusCode;
import io.jooby.WebSocket;
import io.jooby.WebSocketCloseStatus;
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
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.AgentRunner;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The websocket gateway, on Jooby/Netty.
 *
 * <p>The Jooby port of the Javalin websocket gateway, and the sibling of the Jooby HTTP and SSE gateways:
 * the same queued single-agent cache client (an inbound command queue plus a response ring buffer, decoded
 * on one agent thread) fronts the subscription services, their observers and the near cache, so none of
 * those need cross-thread synchronisation. Only the transport changes - Javalin/Jetty websockets become
 * Jooby/Netty websockets.</p>
 */
@Log4j2
public class WebsocketApplication extends Jooby {

    public static final String PROMO_MICROMETER_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    public static final int TERM_SIZE_MULTIPLE = 4;
    @Setter
    private static int DEFAULT_WS_PORT = 7071;
    private static final String CACHE_API_PREFIX = "/api/ws/v1/cache/";
    private static final String CACHE_MULTI_SUB_API_PREFIX = "/api/ws/v1/caches/";
    private static final String COUNTERS_API_PREFIX = "/api/ws/v1/counter/";
    private static final String COUNTERS_MULTI_SUB_API_PREFIX = "/api/ws/v1/counters/";
    private static final String BIDI_API = "/api/ws/v1/bidi";
    private static final String NEAR_CACHES_API = "/api/v1/near/caches";
    private static final String NEAR_CACHE_API_PREFIX = "/api/v1/near/cache/";
    private static final String NEAR_COUNTERS_CACHES_API = "/api/v1/near/counters-caches";
    private static final String NEAR_COUNTERS_API_PREFIX = "/api/v1/near/counters/";
    private static final String LIVENESS = "/liveness/";
    private static final String READINESS = "/readiness/";
    private static final String GATEWAY_INFO = "/gatewayInfo";
    // Queued cache client agent: inbound websocket work (subscribe/unsubscribe/commands/teardown and near
    // cache prime/stop/reads) is handed to the single agent thread as command objects via an executor, and
    // egress responses are decoded on that same thread off a ring buffer, so the subscription services, their
    // observers and the near cache are all touched by one thread and need no cross-thread synchronisation.
    private static final int CACHE_CLIENT_QUEUE_CAPACITY = 64 * 1024;
    private static final int MAX_COMMANDS_PER_CYCLE = 256;
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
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
    private static final Map<String, WebSocket> activeSessions = new ConcurrentHashMap<>();

    public static final CacheStatsTracker statsTracker = new CacheStatsTracker();

    public static String tracingServiceName;

    private static AgentRunner agentRunner;
    private static MediaDriver mediaDriver;
    private static boolean CLUSTERED_MODE;
    public static int BOUND_PORT;
    /** The static gateway info payload, built lazily on first request and cached for the process lifetime. */
    private static volatile GatewayInfo gatewayInfo;
    private static PrometheusMeterRegistry metricsRegistry;
    private static WebGatewayMetrics metrics;
    private static CacheWsRouteHandlers cacheHandlers;
    private static CountersWsRouteHandlers countersHandlers;
    // Visible for testing.
    static BidiWsRouteHandler bidiHandler;

    public static void main(String[] args) {
        BOUND_PORT = startWebsocketInterface(DEFAULT_WS_PORT);
    }

    public static int startWebsocketInterface(int port) {
        System.out.println("Starting Websocket interface");
        initMetrics();
        tracingServiceName = System.getenv("OTEL_SERVICE_NAME");
        nearCacheEnabled = Boolean.parseBoolean(System.getProperty("NEAR_CACHE_ENABLED",
                System.getenv().getOrDefault("NEAR_CACHE_ENABLED", "false")));
        System.out.println("Near cache hydration enabled: " + nearCacheEnabled);

        var boundPort = startHTTPServer(port);
        setupCacheConnection();

        log.info("Started websocket on port {}", boundPort);
        return boundPort;
    }

    /**
     * Build the Micrometer registry that backs the {@code /prometheus} endpoint, giving the interface
     * JVM/process metrics plus the web gateway subscription and operation metrics, on the same Micrometer
     * path the HTTP and SSE interfaces use.
     */
    private static void initMetrics() {
        metricsRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        metricsRegistry.config().commonTags("application", "aeron-cache-ws");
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
                "http://localhost:3005",
                "http://localhost"))));

        ws(CACHE_API_PREFIX + "hydrate/{cacheId}", (ctx, configurer) -> cacheHandlers.handleSingleCacheWsWithHydration(configurer));
        ws(CACHE_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", (ctx, configurer) -> cacheHandlers.handleMultiCacheWsWithHydration(configurer));
        ws(CACHE_API_PREFIX + "{cacheId}", (ctx, configurer) -> cacheHandlers.handleSingleCacheWs(configurer));
        ws(CACHE_MULTI_SUB_API_PREFIX + "{cacheIds}", (ctx, configurer) -> cacheHandlers.handleMultiCacheWs(configurer));

        ws(COUNTERS_API_PREFIX + "hydrate/{cacheId}", (ctx, configurer) -> countersHandlers.handleSingleCacheWsWithHydration(configurer));
        ws(COUNTERS_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", (ctx, configurer) -> countersHandlers.handleMultiCacheWsWithHydration(configurer));
        ws(COUNTERS_API_PREFIX + "{cacheId}", (ctx, configurer) -> countersHandlers.handleSingleCacheWs(configurer));
        ws(COUNTERS_MULTI_SUB_API_PREFIX + "{cacheIds}", (ctx, configurer) -> countersHandlers.handleMultiCacheWs(configurer));

        // Jooby handles each websocket frame as its own worker pool task, so a client's frames can overtake each other.
        // Running the route inline keeps its callbacks on the socket's event loop, in order, so they must not block.
        dispatch(Runnable::run, () -> ws(BIDI_API, (ctx, configurer) -> bidiHandler.handleBidi(configurer)));

        get(LIVENESS, WebsocketApplication::handleGetLiveness);
        get(READINESS, WebsocketApplication::handleGetReadiness);
        get("/prometheus", ctx -> {
            ctx.setResponseType(PROMO_MICROMETER_CONTENT_TYPE);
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
        var cacheId = ctx.path("cacheId").value();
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
        var cacheId = ctx.path("cacheId").value();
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
     * and cached. Describes the websocket surface, this gateway's mode and its backend connection. Served as
     * JSON by Jooby's Jackson module.
     *
     * @return the gateway info.
     */
    private static GatewayInfo gatewayInfo() {
        var info = gatewayInfo;
        if (info == null) {
            var prefixes = new ArrayList<>(List.of(CACHE_API_PREFIX, CACHE_MULTI_SUB_API_PREFIX,
                    COUNTERS_API_PREFIX, COUNTERS_MULTI_SUB_API_PREFIX, BIDI_API));
            var capabilities = new ArrayList<>(List.of("bidi", "hydrate"));
            if (nearCacheEnabled) {
                prefixes.add(NEAR_CACHE_API_PREFIX);
                prefixes.add(NEAR_COUNTERS_API_PREFIX);
                capabilities.add("nearCache");
            }
            var api = GatewayApiInfo.http(GatewayType.WS.protocol(), BOUND_PORT, List.copyOf(prefixes), List.copyOf(capabilities));
            info = GatewayInfoFactory.build(GatewayType.WS, CLUSTERED_MODE, nearCacheEnabled, api);
            gatewayInfo = info;
        }
        return info;
    }

    /**
     * Register a connected websocket session.
     *
     * @param sessionId the websocket session id.
     * @param ws        the websocket, used to close the session.
     */
    public static void registerSession(String sessionId, WebSocket ws) {
        activeSessions.put(sessionId, ws);
    }

    /**
     * Deregister a websocket session when it closes.
     *
     * @param sessionId the websocket session id.
     */
    public static void deregisterSession(String sessionId) {
        activeSessions.remove(sessionId);
    }

    /**
     * Raw backend connectivity callback from {@link ReconnectingAeronCache} (cluster egress thread) or
     * {@link ResponseChannelCacheConnector} (its poller thread).
     * Routed through the reconnect coordinator, which clears/re-primes the near cache and decides when the
     * gateway becomes ready again (see {@link #onReadyChanged(boolean)}).
     *
     * @param connected whether the backend cache connection is up.
     */
    private static void onRawConnectionChanged(boolean connected) {
        // Marshal onto the agent thread (this can fire from the bootstrap, agent or Aeron conductor thread) so
        // the near cache clear/re-prime and the ready-flag flip stay single-threaded.
        cacheClientExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
    }

    /**
     * Run inbound websocket work on the single cache client agent thread, so the subscription services and
     * near cache are only ever touched there. The work is fire-and-forget: any response is sent back
     * asynchronously to the websocket session from the agent thread, so the request worker does not block.
     *
     * @param task the inbound work to marshal onto the agent thread.
     */
    public static void onAgentThread(Runnable task) {
        cacheClientExecutor.submit(task::run);
    }

    /**
     * Run a near cache management request on the agent thread and block the calling request worker until it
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
     * React to a change in readiness (transport connected AND near cache re-hydrated), as decided by the
     * reconnect coordinator. On loss, disconnect every client so none sits on a dead or stale subscription.
     *
     * @param ready whether the gateway is ready to serve.
     */
    private static void onReadyChanged(boolean ready) {
        clusterConnected.set(ready);
        if (!ready) {
            disconnectAllSessions();
        }
    }

    /**
     * Whether the gateway is ready to accept new subscriptions: the backend transport is connected and the
     * near cache has been re-hydrated since the last reconnect. Used by the subscription gates.
     *
     * @return true if ready to serve.
     */
    public static boolean isReady() {
        return clusterConnected.get() && cache != null && cache.isConnected();
    }

    /**
     * Close every connected websocket client session with {@code SERVICE_OVERLOAD} (try-again-later). New
     * connections are refused while the backend is down, so the set stays empty until the backend is
     * reachable again.
     */
    private static void disconnectAllSessions() {
        log.warn("Backend cache connection lost - disconnecting {} websocket client session(s)", activeSessions.size());
        for (var entry : activeSessions.entrySet()) {
            try {
                entry.getValue().close(WebSocketCloseStatus.SERVICE_OVERLOAD);
            } catch (Exception e) {
                log.warn("Error closing websocket session {} on backend disconnect", entry.getKey(), e);
            }
        }
        activeSessions.clear();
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
                WsIdleStrategies.unclusteredIdleStrategy.get(),
                aeron.context().idleStrategy(),
                "AC-Unclustered-requests-listener",
                WebsocketApplication::onRawConnectionChanged);
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, egressListener, "WSClient",
                aeronDirectory, WebsocketApplication::onRawConnectionChanged);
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
                responseRingBuffer, WsIdleStrategies.clusterClientAgentIdleStrategy.get());
        client = new AeronCacheClusterListener(clientFactory.getBytesCacheResponseDecoder(), clientFactory.getSchemaDetails(),
                SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);
        client.setCountersCacheResponseDecoder(clientFactory.getBytesCountersResponseDecoder());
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
     * Wire the subscription services that run on the agent thread (cache and counters), build the route
     * handlers and the reconnect coordinator. The websocket routes themselves are registered in the Jooby
     * instance initializer.
     */
    private static void wireSubscriptionServices(CacheClientFactory clientFactory) {
        var publisherIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.clusterMessagePublisherIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();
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

        cacheHandlers = new CacheWsRouteHandlers(subscriptionService, metrics);
        countersHandlers = new CountersWsRouteHandlers(countersSubscriptionService, metrics);
        bidiHandler = new BidiWsRouteHandler(subscriptionService, countersSubscriptionService,
                nearCacheManager, countersNearCacheManager, metrics);

        coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), WebsocketApplication::onReadyChanged,
                NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);
    }

    /**
     * Start the single queued cache client agent on its own thread. It drains inbound commands from the
     * executor queue and decodes egress responses off the ring buffer, so one thread owns the subscription
     * services and the near cache.
     */
    private static void startQueuedAgent() {
        var clientAgentIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.clusterClientAgentIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();
        var runnerIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.agentRunnerIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();

        var inboundSource = new QueueInboundCacheRequestSource(cacheClientExecutor, MAX_COMMANDS_PER_CYCLE);
        var agent = new QueuedCacheClientAgent(cache, inboundSource, responseRingBufferSource,
                clientAgentIdleStrategy, "AeronCache-QueuedCacheClient-Agent", true, true);

        log.info("Using queued cache client agent for websocket service: single-threaded subscription services over an inbound command queue and a response ring buffer");
        agentRunner = new AgentRunner(runnerIdleStrategy, new RethrowingErrorHandler(), null, agent);
        AgentRunner.startOnThread(agentRunner);
    }

    private static <V> NearCacheManager<V> newNearCacheManager() {
        // One agent thread owns the near cache, so it is created non-concurrent.
        return ServiceLoader.load(NearCacheManagerFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No NearCacheManagerFactory found."))
                .createBytesKeyedNearCacheManager(false);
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

    private static int startHTTPServer(int port) {
        var serverOptions = new ServerOptions().setPort(port);
        var nettyServer = new NettyServer(serverOptions);
        runApp(new String[0], nettyServer, WebsocketApplication::new);
        log.info("Launched websocket interface on port {}", serverOptions.getPort());
        return serverOptions.getPort();
    }

    /**
     * The current cluster connection used to send subscription requests.
     *
     * @return The cache cluster connection.
     */
    public static AeronCache getCache() {
        return cache;
    }

}
