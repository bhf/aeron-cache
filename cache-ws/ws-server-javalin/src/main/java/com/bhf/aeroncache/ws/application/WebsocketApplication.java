package com.bhf.aeroncache.ws.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.responses.CacheDetails;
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
import com.bhf.aeroncache.services.cache.CacheClientAgent;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.RingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.cache.subscription.NearCacheCoordinator;
import com.bhf.aeroncache.services.cache.impl.RBCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.RBCountersRequestPublisher;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.ClusterClientAgent;
import com.bhf.aeroncache.services.cluster.PreEncodedRingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.services.cluster.impl.RBClusterMessagePublisher;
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
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;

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
    private static final boolean PRE_ENCODE_CACHE_REQUESTS = false;
    // Queued cache client agent: inbound websocket work (subscribe/unsubscribe/commands/teardown and near
    // cache prime/stop/reads) is handed to the single agent thread as command objects via an executor, and
    // egress responses are decoded on that same thread off a ring buffer, so the subscription services, their
    // observers and the near cache are all touched by one thread and need no cross-thread synchronisation.
    // TODO(queued-cache-client-agent): default true so the existing WS/bidi integration tests exercise the
    // queued path; revisit before merge whether production should default on (HTTP already does).
    private static final boolean USE_QUEUED_CLIENT_AGENT =
            Boolean.parseBoolean(System.getProperty("USE_QUEUED_CLIENT_AGENT",
                    System.getenv().getOrDefault("USE_QUEUED_CLIENT_AGENT", "true")));
    /** The queued cache client agent is active, so a single thread owns every observer and near-cache access. */
    private static final boolean QUEUED_AGENT = USE_QUEUED_CLIENT_AGENT && !PRE_ENCODE_CACHE_REQUESTS;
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
        nearCacheManager = nearCacheEnabled ? newNearCacheManager(!QUEUED_AGENT) : null;
        countersNearCacheManager = nearCacheEnabled ? newNearCacheManager(!QUEUED_AGENT) : null;

        var app = startHTTPServer(port);

        try {
            ManyToOneRingBuffer rb = RingBufferUtils.buildRingbuffer(ClusterUtils.getConfiguredTermLength(16777216* TERM_SIZE_MULTIPLE));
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
                // Inbound websocket work is handed to the agent as command objects via the executor; egress
                // responses are copied onto a ring buffer the agent decodes. The subscription services publish
                // directly to the cluster on the agent thread, so they (and the coordinator and routes) are
                // wired after the connection is up (see the queued agent block below).
                cacheClientExecutor = new CacheClientExecutor(CACHE_CLIENT_QUEUE_CAPACITY);
                final ManyToOneRingBuffer responseRb = RingBufferUtils.buildRingbuffer(
                        ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));
                egressListener = new RingBufferAeronCacheClusterListener(new NoOpClusterSessionEventHandler(),
                        responseRb, WsIdleStrategies.clusterClientAgentIdleStrategy.get());
                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                responseRingBufferSource = new ResponseRingBufferSource(responseRb, client, MAX_RESPONSES_PER_CYCLE);
            } else {
                if (PRE_ENCODE_CACHE_REQUESTS) {
                    // We encode the SBE messages before dropping them onto an Agrona RB for
                    // sending directly to the cluster
                    var requestPublisher = new RBClusterMessagePublisher(cache, rb,
                            WsIdleStrategies.clusterMessagePublisherIdleStrategy.get(), cacheRequestEncoder);
                    subscriptionService = new CacheSubscriptionRequestPublisher(requestPublisher, nearCacheManager);
                } else {
                    // Drop normalised cache requests onto an Agrona RB for encoding
                    // to SBE on the Agent thread
                    CacheRequestPublisher rbPublisher = new RBCacheRequestPublisher(rb);
                    subscriptionService = new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager);

                    CacheRequestPublisher<String, String, Long> countersRbPublisher = new RBCountersRequestPublisher(rb);
                    countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersRbPublisher, countersNearCacheManager);
                }

                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                client.setCacheResultsCallbacks(subscriptionService);
                client.setCountersResultsCallbacks(countersSubscriptionService);
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                egressListener = client;

                subscriptionService.registerMetrics(metricsRegistry, "cache");
                if (countersSubscriptionService != null) {
                    countersSubscriptionService.registerMetrics(metricsRegistry, "counters");
                }

                coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), WebsocketApplication::onReadyChanged,
                        NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);

                setupCacheWsRouteHandlers(app);
                setupCountersWsRouteHandlers(app);
                setupBidiWsRouteHandler(app);
                if (nearCacheEnabled) {
                    setupNearCacheManagementRoutes(app);
                }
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
            CLUSTERED_MODE = cacheMode==null || cacheMode.toUpperCase().equals("RAFT");

            System.out.println("Cache mode: "+cacheMode+", using clustered mode: "+CLUSTERED_MODE);

            if (CLUSTERED_MODE) {
                buildClusterConnection(egressIP, ingressEndpoints, aeronCtx.aeronDirectoryName());
            } else {
                final Aeron aeron = Aeron.connect(aeronCtx);
                buildUnclusteredConnection(aeron);
            }

            System.out.println("Building cluster agent for websocket service");
            var clusterClientAgentIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.clusterClientAgentIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();
            var clusterMessagePublisherIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.clusterMessagePublisherIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();
            var agentRunnerIdleStrategy = CLUSTERED_MODE ? WsIdleStrategies.agentRunnerIdleStrategy.get() : WsIdleStrategies.unclusteredIdleStrategy.get();

            var cacheProtocolPublisher = new ClusterMessagePublisher(cache, clusterMessagePublisherIdleStrategy, cacheRequestEncoder);
            var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, clusterMessagePublisherIdleStrategy, countersRequestEncoder);

            final org.agrona.concurrent.Agent agent;
            if (queuedAgent) {
                // The subscription services publish directly to the cluster on the agent thread. Every inbound
                // websocket operation (subscribe/unsubscribe/commands/teardown and near prime/stop/reads) is
                // marshalled onto the agent via the executor (see onAgentThread), and the near-cache update
                // stream is decoded on the agent, so the subscription services, their observers and the near
                // cache are single-threaded. Hydration replay is re-submitted to the agent in bounded chunks
                // (setTaskRunner) so one large replay cannot head-of-line-block live dispatch or decode.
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

                log.info("Using queued cache client agent for websocket service: single-threaded subscription services over an inbound command queue and a response ring buffer");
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
            agentRunner = new AgentRunner(agentRunnerIdleStrategy, errorHandler, errorCounter, agent);
            AgentRunner.startOnThread(agentRunner);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        log.info("Started websocket on port {}", app.port());
        return app.port();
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
     * Run inbound websocket work on the single cache client agent thread when the queued agent is active, so
     * the subscription services and near cache are only ever touched there. The work is fire-and-forget: any
     * response is sent back asynchronously to the websocket session from the agent thread, so the Jetty worker
     * does not block. Without the queued agent the work runs inline on the calling thread.
     *
     * @param task the inbound work to marshal onto the agent thread.
     */
    public static void onAgentThread(Runnable task) {
        if (cacheClientExecutor != null) {
            cacheClientExecutor.submit(task::run);
        } else {
            task.run();
        }
    }

    /**
     * Run a near cache management request on the agent thread and block the calling Jetty worker until it
     * completes, so the synchronous HTTP response is produced on the agent thread (where the near cache lives).
     * Without the queued agent the work runs inline. Mirrors the HTTP gateway's near cache route marshalling.
     *
     * @param task the near cache management work to run on the agent thread.
     */
    private static void onAgentThreadBlocking(Runnable task) {
        if (cacheClientExecutor == null) {
            task.run();
            return;
        }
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
        // the cache API routes stay gated, so traffic is still steered away while disconnected.
        if (LIVENESS.equals(ctx.path())) {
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

}
