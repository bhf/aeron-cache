package com.bhf.aeroncache.http.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.http.config.HttpIdleStrategies;
import com.bhf.aeroncache.http.handlers.CacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.ClusterToolsRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersNearCacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersRouteHandlers;
import com.bhf.aeroncache.http.handlers.HTTPConsumerUtils;
import com.bhf.aeroncache.http.handlers.NearCacheRouteHandlers;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.responses.BulkCacheOpsResponse;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.handlers.NoOpClusterSessionEventHandler;
import com.bhf.aeroncache.services.cache.AeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.GroupedResponseHandler;
import com.bhf.aeroncache.services.cache.impl.CacheResponseMapObservers;
import com.bhf.aeroncache.services.cache.impl.EnqueuingCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import io.aeron.cluster.client.EgressListener;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import com.bhf.aeroncache.services.cache.subscription.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.utils.RingBufferUtils;
import io.aeron.Aeron;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.javalin.Javalin;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;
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
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.bhf.aeroncache.http.handlers.AbstractRouteHandlers.getRequestId;

@Log4j2
public class HttpApplication {

    public static final String PROMO_MICROMETER_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    public static final int TERM_SIZE_MULTIPLE = 4;
    @Setter
    private static int CLUSTER_TOOLS_PORT = 7080;
    @Setter
    private static int DEFAULT_HTTP_PORT = 7070;
    private static final String CACHE_API_PREFIX = "/api/v1/cache/";
    private static final String COUNTERS_API_PREFIX = "/api/v1/counters/";
    private static final String NEAR_CACHE_API_PREFIX = "/api/v1/near/cache/";
    private static final String NEAR_COUNTERS_API_PREFIX = "/api/v1/near/counters/";
    /** Single logical subscription session shared by all near cache subscriptions on this interface. */
    private static final String NEAR_CACHE_SESSION_ID = "http-near-cache";
    /** Single logical subscription session shared by all near counters subscriptions on this interface. */
    private static final String NEAR_COUNTERS_SESSION_ID = "http-near-counters";
    private static final String LIVENESS = "/liveness/";
    private static final String READINESS = "/readiness/";
    private static final String GATEWAY_INFO = "/gatewayInfo";
    private static final int CACHE_CLIENT_QUEUE_CAPACITY = 64 * 1024;
    private static final int MAX_COMMANDS_PER_CYCLE = 256;
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
    private static final long MAX_REQUEST_SIZE_BYTES = 16L * 1024 * 1024;

    private static AeronCacheClusterListener<ReusableString, ReusableString, ReusableString> client;
    /** The egress listener the cluster connection polls into: the raw-copy listener feeding the response ring buffer. */
    private static EgressListener egressListener;
    private static CacheClientExecutor cacheClientExecutor;
    private static ResponseRingBufferSource responseRingBufferSource;
    /** The request publisher the route handlers call: the enqueuing facade in front of the observing publisher. */
    private static CacheRequestConsumingPublisher<ReusableString, ReusableString, ReusableString, String, String, String> cacheRequestPublisher;
    private static CacheRequestConsumingPublisher<ReusableString, ReusableString, ReusableLong, String, String, Long> countersRequestPublisher;
    private static CacheSubscriptionRequestPublisher<ReusableString, ReusableString, ReusableString> subscriptionService;
    private static CacheSubscriptionRequestPublisher<ReusableString, ReusableString, ReusableLong> countersSubscriptionService;
    private static NearCacheManager<Object> nearCacheManager;
    private static NearCacheManager<Object> countersNearCacheManager;
    private static NearCacheRouteHandlers nearCacheHandlers;
    private static CountersNearCacheRouteHandlers countersNearCacheHandlers;
    private static boolean nearCacheEnabled;
    private static AeronCache cache;
    private static final AtomicBoolean clusterConnected = new AtomicBoolean(false);
    private static NearCacheReconnectCoordinator coordinator;
    public static final CacheStatsTracker statsTracker = new CacheStatsTracker();
    private static WebGatewayMetrics metrics;
    public static final Set<String> allCaches = new ConcurrentSkipListSet<>();
    public static final Map<String, Long> cacheToSize = new ConcurrentHashMap<>();
    public static final Set<String> allCounterCaches = new ConcurrentSkipListSet<>();
    public static final Map<String, Long> counterCacheToSize = new ConcurrentHashMap<>();

    public static String tracingServiceName;
    private static AgentRunner agentRunner;
    private static MediaDriver mediaDriver;


    private static List<String> hostArray = new ArrayList<>();
    private static volatile boolean clusteredMode = true;
    public static int BOUND_PORT;
    /** The static gateway info payload, built lazily on first request and cached for the process lifetime. */
    private static volatile GatewayInfo gatewayInfo;

    public static void main(String[] args) {
        var cacheMode = System.getenv("CACHE_MODE");
        final boolean CLUSTERED_MODE = cacheMode == null || cacheMode.toUpperCase().equals("RAFT");

        System.out.println("Cache mode: " + cacheMode + ", using clustered mode: " + CLUSTERED_MODE);
        BOUND_PORT = startHTTPInterface(DEFAULT_HTTP_PORT, CLUSTERED_MODE);
    }

    public static int startHTTPInterface(int port, boolean useClusteredMode) {
        clusteredMode = useClusteredMode;

        System.out.println("Starting HTTP interface");
        tracingServiceName = System.getenv("OTEL_SERVICE_NAME");
        nearCacheEnabled = Boolean.parseBoolean(System.getenv().getOrDefault("NEAR_CACHE_ENABLED", "false"));
        System.out.println("Near cache endpoints enabled: " + nearCacheEnabled);

        var app = startHTTPServer(port);

        try {
            var clientFactory = getCacheClientFactory();
            buildQueuedCacheClient(clientFactory);
            connectToCluster(useClusteredMode);
            wireRequestPipeline(app, clientFactory);
            startQueuedAgent();
        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }

        var httpPort = app.port();
        log.info("Started HTTP interface on port " + httpPort);
        return httpPort;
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
                responseRingBuffer, HttpIdleStrategies.clusterClientAgentIdleStrategy.get());

        client = new AeronCacheClusterListener(clientFactory.getCacheResponseDecoder(), clientFactory.getSchemaDetails(),
                clientFactory.getIndexSupplier(), clientFactory.getKeySupplier(), clientFactory.getValueSupplier());
        client.setCountersCacheResponseDecoder(clientFactory.getCountersResponseDecoder());
        responseRingBufferSource = new ResponseRingBufferSource(responseRingBuffer, client, MAX_RESPONSES_PER_CYCLE);
    }

    /**
     * Resolve the cluster endpoints, await DNS, open the backend connection (clustered or unclustered) and
     * leave the live connection in {@link #cache}.
     */
    private static void connectToCluster(boolean useClusteredMode) {
        var allHosts = System.getenv("CLUSTER_ADDRESSES");
        System.out.println("POD_ADDRESS=" + System.getenv("POD_ADDRESS"));
        System.out.println("CLUSTER_ADDRESSES=" + allHosts);

        var egressIP = DNSUtils.getThisHostName();
        hostArray = allHosts != null ? List.of(allHosts.split(",")) : List.of("localhost");
        var ingressEndpoints = ClusterUtils.ingressEndpoints(hostArray);

        System.out.println("Awaiting DNS Resolution");
        for (int i = 0; i < hostArray.size(); i++) {
            DNSUtils.awaitDnsResolution(hostArray, i);
        }
        System.out.println("DNS Resolution Complete. Building cluster connection now.");

        var aeronContext = resolveAeronContext();
        if (useClusteredMode) {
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
     * Wire the request pipeline that runs on the agent thread: the observing publishers that correlate
     * responses, the near cache subscription services (when enabled), the enqueuing facade the route handlers
     * call, the reconnect coordinator and the routes.
     */
    private static void wireRequestPipeline(Javalin app, CacheClientFactory clientFactory) {
        var publisherIdleStrategy = HttpIdleStrategies.clusterMessagePublisherIdleStrategy.get();
        var cacheProtocolPublisher = new ClusterMessagePublisher(cache, publisherIdleStrategy, clientFactory.getCacheRequestEncoder());
        var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, publisherIdleStrategy, clientFactory.getCountersRequestEncoder());

        var observingCachePublisher = new ObservingCacheRequestPublisher(cacheProtocolPublisher, new CacheResponseMapObservers<>(false));
        var observingCountersPublisher = new ObservingCacheRequestPublisher<>(countersProtocolPublisher, new CacheResponseMapObservers<>(false));

        if (nearCacheEnabled) {
            wireNearCacheSubscriptions(cacheProtocolPublisher, countersProtocolPublisher,
                    observingCachePublisher, observingCountersPublisher);
        } else {
            client.setCacheResultsCallbacks(observingCachePublisher);
            client.setCountersResultsCallbacks(observingCountersPublisher);
        }

        cacheRequestPublisher = new EnqueuingCacheRequestPublisher<>(cacheClientExecutor, observingCachePublisher);
        countersRequestPublisher = new EnqueuingCacheRequestPublisher<>(cacheClientExecutor, observingCountersPublisher);

        coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), clusterConnected::set,
                NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);
        setupCacheRouteHandlers(app);
        setupCacheCountersRouteHandlers(app);
        setupClusterToolsRouteHandlers(app);
        if (nearCacheEnabled) {
            setupNearCacheManagementRoutes(app);
            setupNearCountersManagementRoutes(app);
        }
    }

    /**
     * Wire the near cache subscription services and their management routes onto the observing publishers, so
     * cluster callbacks keep the local near cache warm alongside the request/response correlation.
     */
    private static void wireNearCacheSubscriptions(ClusterMessagePublisher cacheProtocolPublisher,
                                                   ClusterMessagePublisher countersProtocolPublisher,
                                                   ObservingCacheRequestPublisher observingCachePublisher,
                                                   ObservingCacheRequestPublisher observingCountersPublisher) {
        subscriptionService = new CacheSubscriptionRequestPublisher(cacheProtocolPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID, false);
        countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersProtocolPublisher, countersNearCacheManager, NEAR_COUNTERS_SESSION_ID, false);
        subscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        countersSubscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        subscriptionService.registerMetrics(metrics.registry(), "cache");
        countersSubscriptionService.registerMetrics(metrics.registry(), "counters");
        nearCacheHandlers = new NearCacheRouteHandlers(nearCacheManager, subscriptionService.nearCache(), HttpApplication::getCache);
        countersNearCacheHandlers = new CountersNearCacheRouteHandlers(countersNearCacheManager, countersSubscriptionService.nearCache(), HttpApplication::getCache);
        client.setCacheResultsCallbacks(new GroupedResponseHandler(List.of(observingCachePublisher, subscriptionService)));
        client.setCountersResultsCallbacks(new GroupedResponseHandler(List.of(observingCountersPublisher, countersSubscriptionService)));
    }

    /**
     * Start the single queued cache client agent on its own thread. It drains inbound commands from the
     * executor queue and decodes egress responses off the ring buffer, so one thread owns every observer and
     * the near cache.
     */
    private static void startQueuedAgent() {
        var inboundSource = new QueueInboundCacheRequestSource(cacheClientExecutor, MAX_COMMANDS_PER_CYCLE);
        var agent = new QueuedCacheClientAgent(cache, inboundSource, responseRingBufferSource,
                HttpIdleStrategies.clusterClientAgentIdleStrategy.get(), "AeronCache-QueuedCacheClient-Agent", true, true);

        log.info("Using queued cache client agent: single-threaded observers{} over an inbound command queue and a response ring buffer",
                nearCacheEnabled ? " and near cache" : "");
        agentRunner = new AgentRunner(HttpIdleStrategies.agentRunnerIdleStrategy.get(), new RethrowingErrorHandler(), null, agent);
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
        final FragmentHandler egressFragmentHandler = (buffer, offset, length, header)
                -> egressListener.onMessage(header.sessionId(),
                System.currentTimeMillis(),
                buffer, offset, length, header);

        cache = ResponseChannelCacheConnector.connect(aeron,
                ResponseChannelCacheConnector.requestEndpoint(),
                ResponseChannelCacheConnector.requestStreamId(),
                ResponseChannelCacheConnector.responseControlEndpoint(),
                ResponseChannelCacheConnector.responseStreamId(),
                egressFragmentHandler,
                HttpIdleStrategies.unclusteredIdleStrategy.get(),
                aeron.context().idleStrategy(),
                "AC-Unclustered-requests-listener");

        onRawConnectionChanged(true);
    }

    /**
     * Raw backend connectivity callback from {@link ReconnectingAeronCache}, on the cluster egress thread.
     * Routed through the reconnect coordinator, which clears/re-primes the near cache and decides when the
     * gateway becomes ready again (flipping {@link #clusterConnected}).
     *
     * @param connected whether the backend cluster connection is now up.
     */
    private static void onRawConnectionChanged(boolean connected) {
        // Marshal onto the agent thread (this can fire from the bootstrap, agent or Aeron conductor thread) so
        // the near cache stays single-threaded.
        cacheClientExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
    }

    /**
     * Whether the gateway is ready to serve.
     *
     * @return true if ready to serve.
     */
    private static boolean isReady() {
        return clusterConnected.get() && cache != null && cache.isConnected();
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, egressListener, "HTTPClient",
                aeronDirectory, HttpApplication::onRawConnectionChanged);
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
        registry.config().commonTags("application", "aeron-cache-http");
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
                .beforeMatched(HttpApplication::checkClusterConnectivity)
                .before(CACHE_API_PREFIX + "*", _ -> statsTracker.getTotalOpsCount().incrementAndGet())
                .post(CACHE_API_PREFIX + "bulkops/", counted("bulkOps", HttpApplication::handleBulkOpsRequest))
                .get(LIVENESS, HttpApplication::handleGetLiveness)
                .get(READINESS, HttpApplication::handleGetReadiness)
                .get("/prometheus", ctx -> ctx.contentType(PROMO_MICROMETER_CONTENT_TYPE).result(registry.scrape()))
                .get(GATEWAY_INFO, HttpApplication::handleGatewayInfo)
                .post("baselinePost", HttpApplication::postActionBaseline)
                .get("baselineGet", HttpApplication::getActionBaseline)
                .start(port);
    }

    private static void setupCacheCountersRouteHandlers(Javalin app) {
        var countersHandlers = new CountersRouteHandlers(countersRequestPublisher);
        Handler getItem = nearCacheEnabled ? onNearCacheAgentThread(countersNearCacheHandlers::handleGetItemRequest) : countersHandlers::handleGetItemRequest;
        Handler getCache = nearCacheEnabled ? onNearCacheAgentThread(countersNearCacheHandlers::handleGetCacheRequest) : countersHandlers::handleGetCacheRequest;
        app.put(COUNTERS_API_PREFIX + "<cacheId>", counted("createCounterCache", countersHandlers::handleCreateCacheRequest))
                .get(COUNTERS_API_PREFIX + "<cacheId>/<key>", counted("getCounter", getItem))
                .get(COUNTERS_API_PREFIX + "<cacheId>", counted("getCounterCache", getCache))
                .post(COUNTERS_API_PREFIX + "timed/<cacheId>", counted("putTimedCounter", countersHandlers::handlePutTimedItemRequest))
                .post(COUNTERS_API_PREFIX + "increment/<cacheId>", counted("incrementCounter", countersHandlers::handleIncrementItemRequest))
                .post(COUNTERS_API_PREFIX + "decrement/<cacheId>", counted("decrementCounter", countersHandlers::handleDecrementItemRequest))
                .post(COUNTERS_API_PREFIX + "set/<cacheId>", counted("setCounter", countersHandlers::handleSetItemRequest))
                .post(COUNTERS_API_PREFIX + "<cacheId>/<key>/cancel-removal", counted("cancelCounterRemoval", countersHandlers::handleCancelItemRemovalRequest))
                .post(COUNTERS_API_PREFIX + "<cacheId>", counted("putCounter", countersHandlers::handlePutItemRequest))
                .delete(COUNTERS_API_PREFIX + "<cacheId>/<key>", counted("deleteCounter", countersHandlers::handleDeleteItemRequest))
                .delete(COUNTERS_API_PREFIX + "<cacheId>", counted("deleteCounterCache", countersHandlers::handleDeleteCacheRequest))
                .patch(COUNTERS_API_PREFIX + "<cacheId>", counted("clearCounterCache", countersHandlers::handleClearCacheRequest))
                .get("/api/v1/counters-caches", counted("getCounterCaches", countersHandlers::handleGetCachesRequest))
                .get("/api/v1/counters-stats", counted("getCounterStats", countersHandlers::handleGetStatsRequest));
    }

    /**
     * Wire up the cluster tools / snapshotting endpoints, which fan out to the clustertools sidecars
     * running alongside each cluster node. The sidecar port is read lazily so a late configuration (for
     * example from the monolith launcher) is honoured.
     *
     * @param app The Javalin instance.
     */
    private static void setupClusterToolsRouteHandlers(Javalin app) {
        var clusterToolsHandlers = new ClusterToolsRouteHandlers(hostArray, clusteredMode, () -> CLUSTER_TOOLS_PORT);
        app.post("/api/v1/shutdown", clusterToolsHandlers::handleShutdownCluster)
                .post("/api/v1/snapshot", clusterToolsHandlers::handleTakeSnapshot)
                .post("/api/v1/snapshot-and-purge", clusterToolsHandlers::handleSnapshotAndPurge)
                .get("/api/v1/snapshot-info", clusterToolsHandlers::handleGetSnapshotInfo)
                .get("/api/v1/aeron-counters", clusterToolsHandlers::handleGetAeronCounters);
    }

    /**
     * The near cache reprimers for this gateway (cache and counters), used to seed the reconnect coordinator.
     *
     * @return the near cache reprimers, empty when the near cache is disabled.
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
     * Wrap a near cache route handler so it runs on the single cache client agent thread. Every near cache
     * touch (reads, priming, stopping) then happens on the one thread that also writes the near cache from
     * egress, so the near cache and its coordinator need no cross-thread synchronisation. The Javalin worker
     * hands the work to the agent and blocks until it completes, so the response is produced on the agent
     * thread and sent by Javalin once control returns. The handlers only fire-and-forget cluster subscribes
     * (priming), never awaiting a cluster response, so this cannot deadlock the agent against its own egress
     * poll.
     *
     * @param delegate the near cache handler to marshal onto the agent thread.
     * @return the wrapped handler.
     */
    private static Handler onNearCacheAgentThread(Handler delegate) {
        return ctx -> {
            var done = new CompletableFuture<Void>();
            cacheClientExecutor.submit(() -> {
                try {
                    delegate.handle(ctx);
                    done.complete(null);
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            });
            try {
                done.join();
            } catch (CompletionException e) {
                var cause = e.getCause();
                if (cause instanceof Exception ex) {
                    throw ex;
                }
                throw e;
            }
        };
    }

    /**
     * Wrap a route handler so each invocation records one {@code aeroncache_operations_total} count
     * tagged with the given operation, giving per-endpoint operation metrics on {@code /prometheus}.
     *
     * @param operation the operation name for the {@code operation} tag.
     * @param delegate  the handler to invoke.
     * @return the wrapped handler.
     */
    private static Handler counted(String operation, Handler delegate) {
        return ctx -> {
            metrics.recordOperation(operation);
            delegate.handle(ctx);
        };
    }

    private static void setupCacheRouteHandlers(Javalin app) {
        var handlers = new CacheRouteHandlers(cacheRequestPublisher);
        Handler getItem = nearCacheEnabled ? onNearCacheAgentThread(nearCacheHandlers::handleGetItemRequest) : handlers::handleGetItemRequest;
        Handler getCache = nearCacheEnabled ? onNearCacheAgentThread(nearCacheHandlers::handleGetCacheRequest) : handlers::handleGetCacheRequest;
        app.put(CACHE_API_PREFIX + "<cacheId>", counted("createCache", handlers::handleCreateCacheRequest))
                .get(CACHE_API_PREFIX + "<cacheId>/<key>", counted("getItem", getItem))
                .get(CACHE_API_PREFIX + "<cacheId>", counted("getCache", getCache))
                .post(CACHE_API_PREFIX + "timed/<cacheId>", counted("putTimedItem", handlers::handlePutTimedItemRequest))
                .post(CACHE_API_PREFIX + "<cacheId>/<key>/cancel-removal", counted("cancelItemRemoval", handlers::handleCancelItemRemovalRequest))
                .post(CACHE_API_PREFIX + "<cacheId>", counted("putItem", handlers::handlePutItemRequest))
                .delete(CACHE_API_PREFIX + "<cacheId>/<key>", counted("deleteItem", handlers::handleDeleteItemRequest))
                .delete(CACHE_API_PREFIX + "<cacheId>", counted("deleteCache", handlers::handleDeleteCacheRequest))
                .patch(CACHE_API_PREFIX + "<cacheId>/<key>", counted("patchItem", handlers::handlePatchItemRequest))
                .patch(CACHE_API_PREFIX + "<cacheId>", counted("clearCache", handlers::handleClearCacheRequest))
                .get("/api/v1/caches", counted("getCaches", handlers::handleGetCachesRequest))
                .get("/api/v1/stats", counted("getStats", handlers::handleGetStatsRequest))
                .get("/api/v1/timers", counted("getTimers", handlers::handleGetTimersRequest));
    }

    /**
     * Wire up the near cache management endpoints.
     *
     * @param app The Javalin instance.
     */
    private static void setupNearCacheManagementRoutes(Javalin app) {
        app.get("/api/v1/near/caches", onNearCacheAgentThread(nearCacheHandlers::handleGetNearCachesRequest))
                .post(NEAR_CACHE_API_PREFIX + "<cacheId>", onNearCacheAgentThread(nearCacheHandlers::handlePrimeNearCacheRequest))
                .delete(NEAR_CACHE_API_PREFIX + "<cacheId>", onNearCacheAgentThread(nearCacheHandlers::handleStopNearCacheRequest));
    }

    /**
     * The current cluster connection, supplied to the near cache management handlers so they can prime and
     * stop near caching through the subscription service.
     *
     * @return the cache cluster connection.
     */
    public static AeronCache getCache() {
        return cache;
    }

    /**
     * The request publisher the route handlers use (the enqueuing facade when the queued agent is active,
     * otherwise the observing publisher directly).
     *
     * @return the cache request publisher.
     */
    public static CacheRequestConsumingPublisher<ReusableString, ReusableString, ReusableString, String, String, String> getCachePublisher() {
        return cacheRequestPublisher;
    }

    /**
     * Wire up the near counters management endpoints.
     *
     * @param app The Javalin instance.
     */
    private static void setupNearCountersManagementRoutes(Javalin app) {
        app.get("/api/v1/near/counters-caches", onNearCacheAgentThread(countersNearCacheHandlers::handleGetNearCachesRequest))
                .post(NEAR_COUNTERS_API_PREFIX + "<cacheId>", onNearCacheAgentThread(countersNearCacheHandlers::handlePrimeNearCacheRequest))
                .delete(NEAR_COUNTERS_API_PREFIX + "<cacheId>", onNearCacheAgentThread(countersNearCacheHandlers::handleStopNearCacheRequest));
    }

    /**
     * Handle a request to perform bulk cache operations.
     *
     * @param ctx The context.
     */
    public static void handleBulkOpsRequest(@NotNull Context ctx) {
        try {
            var request = ctx.bodyAsClass(BulkCacheOpsRequest.class);
            log.info("Got bulk cache ops request: {}", request);

            var requestId = getRequestId(ctx);
            CompletableFuture<BulkCacheOpsResponse> future = new CompletableFuture<>();
            Consumer<BulkCacheOpsResult<ReusableString, ReusableString, ReusableString>> consumer = HTTPConsumerUtils.getBulkCacheOpsResultConsumer(future, request.requestId());

            HttpApplication.getCachePublisher().sendBulkOperationsRequest(requestId, request, consumer);

            var response = future.get();

            ctx.status(HTTPStatusUtils.OK);
            ctx.json(response);
        } catch (Exception e) {
            var errorMsg = "Badly formed bulk operation request: " + ctx.body();
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.status(HTTPStatusUtils.BAD_REQUEST);
            ctx.json(badRequest);
        }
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
        if (!isReady()) {
            log.warn("Cluster not connected");
            ctx.status(HTTPStatusUtils.SERVICE_NOT_LIVE);
            var errorResponse = new RequestErrorResponse("Cluster not connected", ErrorMessages.CHECK_ALL_VALUES,
                    CacheOperationStatus.ERROR);
            ctx.json(errorResponse);
            ((JavalinServletContext) ctx).getTasks().clear();
        }
    }

    /**
     * Used to establish a performance baseline for POST requests.
     *
     * @param ctx
     */
    private static void postActionBaseline(Context ctx) {
        statsTracker.getTotalOpsCount().incrementAndGet();
    }

    /**
     * Used to establish a performance baseline for GET requests.
     *
     * @param ctx
     */
    private static void getActionBaseline(Context ctx) {
        statsTracker.getTotalOpsCount().incrementAndGet();
    }


    /**
     * Handle getting details of available caches. Currently only
     * implemented in memory on the HTTP side. Information returned is
     * populated from any previous call to get the stats from the
     * Aeron Cache instance.
     *
     * @param context The context.
     */
    private static void handleGetCachesRequest(Context context) {
        log.info("Got request to get all cache details");
        List<CacheDetails> cacheDetails = new ArrayList<>();
        for (var l : allCaches) {
            var itemCount = cacheToSize.getOrDefault(l, 0L);
            cacheDetails.add(new CacheDetails(l, itemCount));
        }
        context.json(cacheDetails);
    }

    /**
     * Basic configuration for CORS.
     *
     * @return Config for Javalin.
     */
    private static Consumer<JavalinConfig> getHTTPConfig(MicrometerPlugin micrometerPlugin) {
        return config -> {
            config.showJavalinBanner = false;
            config.http.maxRequestSize = MAX_REQUEST_SIZE_BYTES;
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
     * Serve the static gateway info describing this HTTP gateway.
     *
     * @param ctx The context.
     */
    private static void handleGatewayInfo(Context ctx) {
        ctx.status(HTTPStatusUtils.OK);
        ctx.json(gatewayInfo());
    }

    /**
     * The static gateway info for this interface, built once from configuration already resolved at startup
     * and cached. Describes the HTTP REST surface, this gateway's mode and its backend connection.
     *
     * @return the gateway info.
     */
    private static GatewayInfo gatewayInfo() {
        var info = gatewayInfo;
        if (info == null) {
            var prefixes = new ArrayList<>(List.of(CACHE_API_PREFIX, COUNTERS_API_PREFIX));
            var capabilities = new ArrayList<>(List.of("bulkOps", "clusterTools"));
            if (nearCacheEnabled) {
                prefixes.add(NEAR_CACHE_API_PREFIX);
                prefixes.add(NEAR_COUNTERS_API_PREFIX);
                capabilities.add("nearCache");
            }
            var api = GatewayApiInfo.http(GatewayType.HTTP.protocol(), BOUND_PORT, List.copyOf(prefixes), List.copyOf(capabilities));
            info = GatewayInfoFactory.build(GatewayType.HTTP, clusteredMode, nearCacheEnabled, api);
            gatewayInfo = info;
        }
        return info;
    }


}
