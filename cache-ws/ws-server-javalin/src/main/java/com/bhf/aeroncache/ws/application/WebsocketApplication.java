package com.bhf.aeroncache.ws.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.handlers.NoOpClusterSessionEventHandler;
import com.bhf.aeroncache.services.cache.AeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.cache.subscription.NearCacheCoordinator;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.utils.*;
import com.bhf.aeroncache.ws.config.WsIdleStrategies;
import com.bhf.aeroncache.ws.bidi.BidiWsRouteHandler;
import com.bhf.aeroncache.ws.handlers.CacheWsRouteHandlers;
import com.bhf.aeroncache.ws.handlers.CountersWsRouteHandlers;
import io.aeron.Aeron;
import io.aeron.cluster.client.EgressListener;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.javalin.http.servlet.JavalinServletContext;
import io.javalin.micrometer.MicrometerPlugin;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.DiskSpaceMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.AgentRunner;

import io.javalin.websocket.WsCloseStatus;
import io.javalin.websocket.WsContext;

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Log4j2
public class WebsocketApplication {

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
    private static final Map<String, WsContext> activeSessions = new ConcurrentHashMap<>();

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

    public static void main(String[] args) {
        BOUND_PORT = startWebsocketInterface(DEFAULT_WS_PORT);
    }

    public static int startWebsocketInterface(int port) {
        System.out.println("Starting Websocket interface");
        tracingServiceName = System.getenv("OTEL_SERVICE_NAME");
        nearCacheEnabled = Boolean.parseBoolean(System.getProperty("NEAR_CACHE_ENABLED",
                System.getenv().getOrDefault("NEAR_CACHE_ENABLED", "false")));
        System.out.println("Near cache hydration enabled: " + nearCacheEnabled);
        var app = startHTTPServer(port);

        try {
            var clientFactory = getCacheClientFactory();
            buildQueuedCacheClient(clientFactory);
            connectToCluster();
            wireRequestPipeline(app, clientFactory);
            startQueuedAgent();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        log.info("Started websocket on port {}", app.port());
        return app.port();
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
     * Wire the subscription services that run on the agent thread (cache and counters), their reconnect
     * coordinator and the websocket routes.
     */
    private static void wireRequestPipeline(Javalin app, CacheClientFactory clientFactory) {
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

        coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), WebsocketApplication::onReadyChanged,
                NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);

        setupCacheWsRouteHandlers(app);
        setupCountersWsRouteHandlers(app);
        setupBidiWsRouteHandler(app);
        if (nearCacheEnabled) {
            setupNearCacheManagementRoutes(app);
        }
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
                "AC-Unclustered-requests-listener");

        onRawConnectionChanged(true);
    }

    /**
     * Register a connected websocket session.
     *
     * @param sessionId the websocket session id.
     * @param ctx       the websocket context, used to close the session.
     */
    public static void registerSession(String sessionId, WsContext ctx) {
        activeSessions.put(sessionId, ctx);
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
     * Raw backend connectivity callback from {@link ReconnectingAeronCache}, on the cluster egress thread.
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
     * asynchronously to the websocket session from the agent thread, so the Jetty worker does not block.
     *
     * @param task the inbound work to marshal onto the agent thread.
     */
    public static void onAgentThread(Runnable task) {
        cacheClientExecutor.submit(task::run);
    }

    /**
     * Run a near cache management request on the agent thread and block the calling Jetty worker until it
     * completes, so the synchronous HTTP response is produced on the agent thread (where the near cache lives).
     * Mirrors the HTTP gateway's near cache route marshalling.
     *
     * @param task the near cache management work to run on the agent thread.
     */
    private static void onAgentThreadBlocking(Runnable task) {
        var done = new CompletableFuture<Void>();
        cacheClientExecutor.submit(() -> {
            try {
                task.run();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        try {
            done.join();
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
     * Close every connected websocket client session with {@code TRY_AGAIN_LATER}. New connections are
     * refused while the backend is down, so the set stays empty until the backend is reachable again.
     */
    private static void disconnectAllSessions() {
        log.warn("Backend cache connection lost - disconnecting {} websocket client session(s)", activeSessions.size());
        for (var entry : activeSessions.entrySet()) {
            try {
                entry.getValue().closeSession(WsCloseStatus.TRY_AGAIN_LATER, "Backend cache not connected");
            } catch (Exception e) {
                log.warn("Error closing websocket session {} on backend disconnect", entry.getKey(), e);
            }
        }
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, egressListener, "WSClient",
                aeronDirectory, WebsocketApplication::onRawConnectionChanged);
        reconnectingCache.connect();
        cache = reconnectingCache;
    }

    /**
     * Start up a HTTP server for REST requests.
     *
     * @return The wired up Javalin instance.
     */
    private static Javalin startHTTPServer(int port) {

        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().commonTags("application", "aeron-cache-ws");
        metricsRegistry = registry;
        metrics = new WebGatewayMetrics(registry);

        new ClassLoaderMetrics().bindTo(registry);
        new JvmMemoryMetrics().bindTo(registry);
        new JvmGcMetrics().bindTo(registry);
        new JvmThreadMetrics().bindTo(registry);
        new UptimeMetrics().bindTo(registry);
        new ProcessorMetrics().bindTo(registry);
        new DiskSpaceMetrics(new File(System.getProperty("user.dir"))).bindTo(registry);

        MicrometerPlugin micrometerPlugin =
                new MicrometerPlugin(micrometerPluginConfig -> micrometerPluginConfig.registry = registry);
        var config = getHTTPConfig(micrometerPlugin);

        return Javalin.create(config)
                .beforeMatched(WebsocketApplication::checkClusterConnectivity)
                .before(CACHE_API_PREFIX + "*", _ -> statsTracker.getTotalOpsCount().incrementAndGet())
                .get(LIVENESS, WebsocketApplication::handleGetLiveness)
                .get(READINESS, WebsocketApplication::handleGetReadiness)
                .get("/prometheus", ctx -> ctx.contentType(PROMO_MICROMETER_CONTENT_TYPE).result(registry.scrape()))
                .get(GATEWAY_INFO, WebsocketApplication::handleGatewayInfo)
                .start(port);
    }

    /**
     * Register the websocket routes for regular cache subscriptions.
     *
     * @param app The Javalin instance.
     */
    private static void setupCacheWsRouteHandlers(Javalin app) {
        var handlers = new CacheWsRouteHandlers(subscriptionService, metrics);
        app.ws(CACHE_API_PREFIX + "hydrate/{cacheId}", handlers::handleSingleCacheWsWithHydration)
                .ws(CACHE_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", handlers::handleMultiCacheWsWithHydration)
                .ws(CACHE_API_PREFIX + "{cacheId}", handlers::handleSingleCacheWs)
                .ws(CACHE_MULTI_SUB_API_PREFIX + "{cacheIds}", handlers::handleMultiCacheWs);
    }

    /**
     * Register the HTTP management routes for the near cache: list warm caches and stop near caching a
     * cache. Only registered when the near cache is enabled.
     *
     * @param app The Javalin instance.
     */
    private static void setupNearCacheManagementRoutes(Javalin app) {
        app.get(NEAR_CACHES_API, ctx -> onAgentThreadBlocking(() -> handleGetNearCaches(ctx, subscriptionService.nearCache())))
                .post(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handlePrimeNearCache(ctx, subscriptionService.nearCache())))
                .delete(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handleStopNearCache(ctx, subscriptionService.nearCache())))
                .get(NEAR_COUNTERS_CACHES_API, ctx -> onAgentThreadBlocking(() -> handleGetNearCaches(ctx, countersSubscriptionService.nearCache())))
                .post(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handlePrimeNearCache(ctx, countersSubscriptionService.nearCache())))
                .delete(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> onAgentThreadBlocking(() -> handleStopNearCache(ctx, countersSubscriptionService.nearCache())));
    }

    /**
     * List the caches currently kept warm in the given near cache, with their local item counts.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to list.
     */
    private static void handleGetNearCaches(Context ctx, NearCacheCoordinator nearCache) {
        log.info("Got request to list warm near caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCache.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCache.nearCacheItemCount(cacheId)));
        }
        ctx.status(HTTPStatusUtils.OK);
        ctx.json(warmCaches);
    }

    /**
     * Stop near caching a cache: drop the internal subscription and remove the local copy. Active client
     * subscriptions are not affected.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to stop caching in.
     */
    private static void handleStopNearCache(Context ctx, NearCacheCoordinator nearCache) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            log.info("Got request to stop near caching cacheId {}", cacheId);
            var wasCached = nearCache.stopNearCaching(cache, cacheId);
            ctx.status(HTTPStatusUtils.OK);
            ctx.json(new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS));
        } catch (Exception e) {
            var errorMsg = "Badly formed request to stop near caching cacheId " + ctx.pathParam("cacheId");
            log.warn(errorMsg);
            statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    /**
     * Prime a cache in the given near cache: start the internal near cache subscription (requesting a
     * snapshot) so the local copy is warmed up front, before any hydrating client subscription arrives.
     * Idempotent - priming a cache that is already warm succeeds with {@code wasAlreadyWarm=true} and does
     * not re-subscribe.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to prime.
     */
    private static void handlePrimeNearCache(Context ctx, NearCacheCoordinator nearCache) {
        try {
            var cacheId = ctx.pathParam("cacheId");
            log.info("Got request to prime near caching cacheId {}", cacheId);
            var primed = nearCache.primeNearCache(cache, cacheId);
            ctx.status(HTTPStatusUtils.OK);
            ctx.json(new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS));
        } catch (Exception e) {
            var errorMsg = "Badly formed request to prime near caching cacheId " + ctx.pathParam("cacheId");
            log.warn(errorMsg);
            statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
    }

    /**
     * Register the websocket routes for counter cache subscriptions.
     *
     * @param app The Javalin instance.
     */
    private static void setupCountersWsRouteHandlers(Javalin app) {
        var handlers = new CountersWsRouteHandlers(countersSubscriptionService, metrics);
        app.ws(COUNTERS_API_PREFIX + "hydrate/{cacheId}", handlers::handleSingleCacheWsWithHydration)
                .ws(COUNTERS_MULTI_SUB_API_PREFIX + "hydrate/{cacheIds}", handlers::handleMultiCacheWsWithHydration)
                .ws(COUNTERS_API_PREFIX + "{cacheId}", handlers::handleSingleCacheWs)
                .ws(COUNTERS_MULTI_SUB_API_PREFIX + "{cacheIds}", handlers::handleMultiCacheWs);
    }

    /**
     * Register the single bidirectional websocket endpoint that carries the full command surface plus
     * dynamic subscribe/unsubscribe, correlated per request. The one-directional subscription routes
     * remain available unchanged.
     *
     * @param app The Javalin instance.
     */
    private static void setupBidiWsRouteHandler(Javalin app) {
        var handler = new BidiWsRouteHandler(subscriptionService, countersSubscriptionService,
                nearCacheManager, countersNearCacheManager, metrics);
        app.ws(BIDI_API, handler::handleBidi);
    }

    private static void checkClusterConnectivity(Context ctx) {
        // Liveness must reflect process health, not backend connectivity, so it is never gated here: a
        // backend outage must not turn the liveness probe into a kubelet-driven pod restart. Readiness and
        // the cache API routes stay gated, so traffic is still steered away while disconnected. Gateway info
        // is static configuration and stays available during an outage (it is most useful then), so it is
        // exempt too.
        if (LIVENESS.equals(ctx.path()) || GATEWAY_INFO.equals(ctx.path())) {
            return;
        }
        if (cache == null || !cache.isConnected()) {
            log.warn("Cluster not connected");
            ctx.status(HTTPStatusUtils.SERVICE_NOT_LIVE);
            var errorResponse = new RequestErrorResponse("Cluster not connected", ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.json(errorResponse);
            ((JavalinServletContext) ctx).getTasks().clear();
        }
    }

    /**
     * The current cluster connection used to send subscription requests.
     *
     * @return The cache cluster connection.
     */
    public static AeronCache getCache() {
        return cache;
    }

    /**
     * Whether the service is running against a Raft cluster (as opposed to unclustered mode).
     *
     * @return {@code true} if clustered mode is in use.
     */
    public static boolean isClusteredMode() {
        return CLUSTERED_MODE;
    }

    /**
     * Basic configuration for CORS.
     *
     * @return Config for Javalin.
     */
    private static Consumer<JavalinConfig> getHTTPConfig(MicrometerPlugin micrometerPlugin) {
        return config -> {
            config.showJavalinBanner = false;
            config.bundledPlugins.enableCors(cors -> {
                cors.addRule(it -> {
                    CorsUtils.getAllowedOrigins("http://localhost:3000",
                            "http://localhost:3001",
                            "http://localhost:3002",
                            "http://localhost:3003",
                            "http://localhost:3004",
                            "http://localhost:3005", "http://localhost").forEach(it::allowHost);
                });
            });

            config.registerPlugin(micrometerPlugin);
        };
    }

    /**
     * Is the application ready to process requests.
     *
     * @param ctx The context.
     */
    private static void handleGetReadiness(Context ctx) {
        if (clusterConnected.get()) {
            ctx.status(HTTPStatusUtils.SERVICE_READY);
            ctx.result("Ready");
        } else {
            ctx.status(HTTPStatusUtils.SERVICE_NOT_READY);
            ctx.result("Cluster not connected");
        }
    }

    /**
     * Is the application live and running. Liveness reflects process health only: answering this probe at
     * all proves the process is up. Backend cluster connectivity is reported separately by
     * {@link #handleGetReadiness(Context)}, so a backend outage pulls the pod out of the Service rotation
     * (not-ready) without causing kubelet to restart it.
     *
     * @param ctx The context.
     */
    private static void handleGetLiveness(Context ctx) {
        ctx.status(HTTPStatusUtils.SERVICE_LIVE);
        ctx.result("Live");
    }

    /**
     * Serve the static gateway info describing this websocket gateway.
     *
     * @param ctx The context.
     */
    private static void handleGatewayInfo(Context ctx) {
        ctx.status(HTTPStatusUtils.OK);
        ctx.json(gatewayInfo());
    }

    /**
     * The static gateway info for this interface, built once from configuration already resolved at startup
     * and cached. Describes the websocket surface, this gateway's mode and its backend connection.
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

}
