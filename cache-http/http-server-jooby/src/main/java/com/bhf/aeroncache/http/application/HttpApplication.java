package com.bhf.aeroncache.http.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.http.config.HttpIdleStrategies;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.handlers.CacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.ClusterToolsRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersNearCacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersRouteHandlers;
import com.bhf.aeroncache.http.handlers.HTTPConsumerUtils;
import com.bhf.aeroncache.http.handlers.NearCacheRouteHandlers;
import com.bhf.aeroncache.http.encoding.HttpJsonCodecs;
import com.bhf.aeroncache.http.encoding.HttpResponse;
import com.bhf.aeroncache.http.encoding.JsonResponseEncoder;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.models.ErrorMessages;
import com.bhf.aeroncache.models.ReusableLong;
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
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.GroupedResponseHandler;
import com.bhf.aeroncache.services.cache.impl.CacheResponseBytesMapObservers;
import com.bhf.aeroncache.services.cache.impl.EnqueuingCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import io.aeron.cluster.client.EgressListener;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import com.bhf.aeroncache.services.cache.subscription.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.utils.RingBufferUtils;
import com.bhf.aeroncache.utils.SupplierUtils;
import io.aeron.Aeron;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.jooby.Context;
import io.jooby.Jooby;
import io.jooby.MediaType;
import io.jooby.Route;
import io.jooby.RouterOptions;
import io.jooby.ServerOptions;
import io.jooby.handler.Cors;
import io.jooby.handler.CorsHandler;
import io.jooby.jackson.JacksonModule;
import io.jooby.netty.NettyServer;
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

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static com.bhf.aeroncache.http.handlers.AbstractRouteHandlers.getRequestId;

/**
 * HTTP REST gateway on Jooby + Netty.
 *
 * <p>This is a drop-in reimplementation of the Javalin {@code HttpApplication}: the same package,
 * class name, static launch API ({@link #startHTTPInterface(int, boolean)}, {@link #main(String[])},
 * {@link #BOUND_PORT}, {@link #statsTracker}, {@link #allCaches}, {@link #getCachePublisher()}, ...),
 * routes, status codes and JSON response shapes. Only the web-framework glue differs; the Aeron cache
 * pipeline (queued cache client agent, near cache, egress ring buffer, reconnect coordinator,
 * publishers, metrics) is identical and shared, and the Jooby bootstrap mirrors
 * {@code sse-server-jooby}.</p>
 *
 * <p>Routes are registered in the Jooby instance initializer (Jooby registers all routes before the
 * server starts). The route handler objects they call are built later, in {@link #wireRequestPipeline}
 * once the backend connection is up. That ordering is safe because the connectivity gate rejects every
 * cache route with 503 until {@link #isReady()} is true, and readiness only flips true after the
 * pipeline has been wired.</p>
 */
@Log4j2
public class HttpApplication extends Jooby {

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
    // Registered without a trailing slash: Jooby does not match a request against a route whose registered
    // pattern ends in "/", even with ignoreTrailingSlash on, whereas ignoreTrailingSlash does let a trailing
    // slash in the request match the slash-less route. So "/liveness" matches both "/liveness" and
    // "/liveness/" (the form the container health checks and clients use), but "/liveness/" would match
    // neither.
    private static final String LIVENESS = "/liveness";
    private static final String READINESS = "/readiness";
    private static final String GATEWAY_INFO = "/gatewayInfo";
    private static final int CACHE_CLIENT_QUEUE_CAPACITY = 64 * 1024;
    private static final int MAX_COMMANDS_PER_CYCLE = 256;
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
    private static final long MAX_REQUEST_SIZE_BYTES = 16L * 1024 * 1024;

    private static AeronCacheClusterListener<ReusableBytes, ReusableBytes, ReusableBytes> client;
    /** The egress listener the cluster connection polls into: the raw-copy listener feeding the response ring buffer. */
    private static EgressListener egressListener;
    private static CacheClientExecutor cacheClientExecutor;
    private static ResponseRingBufferSource responseRingBufferSource;
    /** The request publisher the route handlers call: the enqueuing facade in front of the observing publisher. */
    private static CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, ReusableBytes, String, String, String> cacheRequestPublisher;
    private static CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, ReusableLong, String, String, Long> countersRequestPublisher;
    private static CacheSubscriptionRequestPublisher<ReusableBytes, ReusableBytes, ReusableBytes> subscriptionService;
    private static CacheSubscriptionRequestPublisher<ReusableBytes, ReusableBytes, ReusableLong> countersSubscriptionService;
    private static NearCacheManager<Object> nearCacheManager;
    private static NearCacheManager<Object> countersNearCacheManager;
    private static CacheRouteHandlers cacheHandlers;
    private static CountersRouteHandlers countersHandlers;
    private static ClusterToolsRouteHandlers clusterToolsHandlers;
    private static NearCacheRouteHandlers nearCacheHandlers;
    private static CountersNearCacheRouteHandlers countersNearCacheHandlers;
    private static boolean nearCacheEnabled;
    private static AeronCache cache;
    private static final AtomicBoolean clusterConnected = new AtomicBoolean(false);
    private static NearCacheReconnectCoordinator coordinator;
    public static final CacheStatsTracker statsTracker = new CacheStatsTracker();
    /**
     * The HTTP gateway's JSON codec arms (inbound parser + outbound responses), selected once at class
     * load from {@code HTTP_JSON_IMPL} (default dsl-json). Initialised here so it is available both to the
     * instance init block that installs the encoder and to the statically wired request handlers.
     */
    private static final HttpJsonCodecs jsonCodecs = HttpJsonCodecs.fromEnv();
    private static PrometheusMeterRegistry metricsRegistry;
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
    /** The port the Jooby server binds, read by the no-arg instance supplier used by {@code runApp}. */
    private static int PORT;
    /** The static gateway info payload, built lazily on first request and cached for the process lifetime. */
    private static volatile GatewayInfo gatewayInfo;

    /**
     * Register every route. Jooby registers all routes before the server starts, so the handlers are
     * referenced through lambdas evaluated per request - they are wired later by {@link #wireRequestPipeline}.
     * Liveness and gateway info are registered ahead of the connectivity gate so they stay available during a
     * backend outage; everything after the gate is rejected with 503 until the gateway is ready.
     */
    {
        // Match Javalin's default trailing-slash-insensitive routing: the container health checks probe
        // "/readiness" while the route is registered as "/readiness/", and clients hit the cache API both
        // with and without a trailing slash.
        setRouterOptions(new RouterOptions().setIgnoreTrailingSlash(true));
        install(new JacksonModule());
        // Supersede the Jackson module's databinding encoder for JSON output: the hot, fixed-schema response
        // records are written straight to a streaming generator (see JsonResponseEncoder), mirroring the
        // streaming request parse. Registered after the module so it wins the application/json slot; the
        // module stays installed for its decoder and for the response types the encoder delegates back to it.
        encoder(MediaType.json, new JsonResponseEncoder(JacksonModule.create()));
        // Jooby's CorsHandler reads the Origin header via valueOrNull(), which throws+catches a
        // MissingValueException - allocating a full stack trace via fillInStackTrace() - on every request
        // that has no Origin header, i.e. essentially all non-browser traffic on the hot cache path. Gate it
        // on a cheap, non-throwing isPresent() check (isMissing() is just `instanceof MissingValue`) so only
        // genuine cross-origin requests enter the handler. OPTIONS still enters it so preflight is handled.
        // setRoute must delegate to the CorsHandler: that hook marks routes httpOptions=true, which is what
        // makes Jooby register them under OPTIONS so preflight requests reach the handler at all.
        CorsHandler corsHandler = new CorsHandler(new Cors().setOrigin(CorsUtils.getAllowedOrigins(
                "http://localhost:3000",
                "http://localhost:3001",
                "http://localhost:3002",
                "http://localhost:3003",
                "http://localhost:3004",
                "http://localhost:3005", "http://localhost")));
        use(new Route.Filter() {
            @Override
            public Route.Handler apply(Route.Handler next) {
                Route.Handler withCors = corsHandler.apply(next);
                return ctx -> (ctx.header("Origin").isPresent() || ctx.getMethod().equalsIgnoreCase("OPTIONS"))
                        ? withCors.apply(ctx)
                        : next.apply(ctx);
            }

            @Override
            public void setRoute(Route route) {
                corsHandler.setRoute(route);
            }
        });

        get(LIVENESS, HttpApplication::handleGetLiveness);
        get(GATEWAY_INFO, ctx -> gatewayInfo());

        use(connectivityGate());

        get(READINESS, HttpApplication::handleGetReadiness);
        get("/prometheus", ctx -> {
            ctx.setResponseType(PROMO_MICROMETER_CONTENT_TYPE);
            return metricsRegistry.scrape();
        });
        // No trailing slash: Jooby's router will not match a request against a route pattern that ends in
        // "/" even with ignoreTrailingSlash set, so a registered "bulkops/" 404s every POST (see liveness/
        // readiness). Registering "bulkops" matches both /bulkops and /bulkops/.
        post(CACHE_API_PREFIX + "bulkops", counted("bulkOps", HttpApplication::handleBulkOpsRequest));

        registerCacheRoutes();
        registerCountersRoutes();
        registerClusterToolsRoutes();
        if (nearCacheEnabled) {
            registerNearCacheManagementRoutes();
            registerNearCountersManagementRoutes();
        }
    }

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

        initMetrics();

        var boundPort = startHTTPServer(port);

        try {
            var clientFactory = getCacheClientFactory();
            buildQueuedCacheClient(clientFactory);
            connectToCluster(useClusteredMode);
            wireRequestPipeline(clientFactory);
            startQueuedAgent();
        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }

        BOUND_PORT = boundPort;
        log.info("Started HTTP interface on port " + boundPort);
        return boundPort;
    }

    /**
     * Build the Micrometer registry that backs the {@code /prometheus} endpoint and the per-operation
     * gateway metrics. Replaces Javalin's Micrometer plugin with the manual wiring Jooby needs (the same
     * approach the SSE gateway uses), binding the JVM/process meters and the common application tag.
     */
    private static void initMetrics() {
        metricsRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        metricsRegistry.config().commonTags("application", "aeron-cache-http");
        new ClassLoaderMetrics().bindTo(metricsRegistry);
        new JvmMemoryMetrics().bindTo(metricsRegistry);
        new JvmGcMetrics().bindTo(metricsRegistry);
        new JvmThreadMetrics().bindTo(metricsRegistry);
        new UptimeMetrics().bindTo(metricsRegistry);
        new ProcessorMetrics().bindTo(metricsRegistry);
        new DiskSpaceMetrics(new File(System.getProperty("user.dir"))).bindTo(metricsRegistry);
        metrics = new WebGatewayMetrics(metricsRegistry);
    }

    /**
     * Start the Jooby HTTP server on Netty and return the bound port (the ephemeral port when {@code port}
     * is 0). Mirrors the SSE gateway's bootstrap.
     *
     * @param port the port to bind, or 0 for an ephemeral port.
     * @return the bound port.
     */
    private static int startHTTPServer(int port) {
        PORT = port;
        var serverOptions = new ServerOptions()
                .setPort(port)
                .setMaxRequestSize((int) MAX_REQUEST_SIZE_BYTES);
        var nettyServer = new NettyServer(serverOptions);
        runApp(new String[]{}, nettyServer, HttpApplication::new);
        log.info("Launched HTTP interface on port {}", serverOptions.getPort());
        return serverOptions.getPort();
    }

    /**
     * The connectivity gate: a Jooby filter wrapping every route registered after it. It counts cache-API
     * operations and, when the gateway is not ready, short-circuits with a 503 error (so traffic is steered
     * away during a backend outage). Liveness and gateway info are registered before this filter and so are
     * never gated. Mirrors the Javalin {@code beforeMatched} connectivity check.
     *
     * @return the connectivity gate filter.
     */
    private static Route.Filter connectivityGate() {
        return next -> ctx -> {
            if (ctx.getRequestPath().startsWith(CACHE_API_PREFIX)) {
                statsTracker.getTotalOpsCount().incrementAndGet();
            }
            if (!isReady()) {
                log.warn("Cluster not connected");
                ctx.setResponseCode(HTTPStatusUtils.SERVICE_NOT_LIVE);
                return new RequestErrorResponse("Cluster not connected", ErrorMessages.CHECK_ALL_VALUES,
                        CacheOperationStatus.ERROR);
            }
            return next.apply(ctx);
        };
    }

    private void registerCacheRoutes() {
        Route.Handler getItem = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> nearCacheHandlers.handleGetItemRequest(ctx))
                : ctx -> cacheHandlers.handleGetItemRequest(ctx);
        Route.Handler getCache = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> nearCacheHandlers.handleGetCacheRequest(ctx))
                : ctx -> cacheHandlers.handleGetCacheRequest(ctx);
        Route.Handler getCacheHash = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> nearCacheHandlers.handleGetCacheHashRequest(ctx))
                : ctx -> cacheHandlers.handleGetCacheHashRequest(ctx);

        put(CACHE_API_PREFIX + "{cacheId}", counted("createCache", ctx -> cacheHandlers.handleCreateCacheRequest(ctx)));
        get(CACHE_API_PREFIX + "hash/{cacheId}", counted("getCacheHash", getCacheHash));
        get(CACHE_API_PREFIX + "{cacheId}/{key}", counted("getItem", getItem));
        get(CACHE_API_PREFIX + "{cacheId}", counted("getCache", getCache));
        post(CACHE_API_PREFIX + "timed/{cacheId}", counted("putTimedItem", ctx -> cacheHandlers.handlePutTimedItemRequest(ctx)));
        post(CACHE_API_PREFIX + "{cacheId}/{key}/cancel-removal", counted("cancelItemRemoval", ctx -> cacheHandlers.handleCancelItemRemovalRequest(ctx)));
        post(CACHE_API_PREFIX + "{cacheId}", counted("putItem", ctx -> cacheHandlers.handlePutItemRequest(ctx)));
        delete(CACHE_API_PREFIX + "{cacheId}/{key}", counted("deleteItem", ctx -> cacheHandlers.handleDeleteItemRequest(ctx)));
        delete(CACHE_API_PREFIX + "{cacheId}", counted("deleteCache", ctx -> cacheHandlers.handleDeleteCacheRequest(ctx)));
        patch(CACHE_API_PREFIX + "{cacheId}/{key}", counted("patchItem", ctx -> cacheHandlers.handlePatchItemRequest(ctx)));
        patch(CACHE_API_PREFIX + "{cacheId}", counted("clearCache", ctx -> cacheHandlers.handleClearCacheRequest(ctx)));
        get("/api/v1/caches", counted("getCaches", ctx -> cacheHandlers.handleGetCachesRequest(ctx)));
        get("/api/v1/stats", counted("getStats", ctx -> cacheHandlers.handleGetStatsRequest(ctx)));
        get("/api/v1/timers", counted("getTimers", ctx -> cacheHandlers.handleGetTimersRequest(ctx)));
    }

    private void registerCountersRoutes() {
        Route.Handler getItem = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handleGetItemRequest(ctx))
                : ctx -> countersHandlers.handleGetItemRequest(ctx);
        Route.Handler getCache = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handleGetCacheRequest(ctx))
                : ctx -> countersHandlers.handleGetCacheRequest(ctx);
        Route.Handler getCacheHash = nearCacheEnabled
                ? onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handleGetCacheHashRequest(ctx))
                : ctx -> countersHandlers.handleGetCacheHashRequest(ctx);

        put(COUNTERS_API_PREFIX + "{cacheId}", counted("createCounterCache", ctx -> countersHandlers.handleCreateCacheRequest(ctx)));
        get(COUNTERS_API_PREFIX + "hash/{cacheId}", counted("getCounterCacheHash", getCacheHash));
        get(COUNTERS_API_PREFIX + "{cacheId}/{key}", counted("getCounter", getItem));
        get(COUNTERS_API_PREFIX + "{cacheId}", counted("getCounterCache", getCache));
        post(COUNTERS_API_PREFIX + "timed/{cacheId}", counted("putTimedCounter", ctx -> countersHandlers.handlePutTimedItemRequest(ctx)));
        post(COUNTERS_API_PREFIX + "increment/{cacheId}", counted("incrementCounter", ctx -> countersHandlers.handleIncrementItemRequest(ctx)));
        post(COUNTERS_API_PREFIX + "decrement/{cacheId}", counted("decrementCounter", ctx -> countersHandlers.handleDecrementItemRequest(ctx)));
        post(COUNTERS_API_PREFIX + "set/{cacheId}", counted("setCounter", ctx -> countersHandlers.handleSetItemRequest(ctx)));
        post(COUNTERS_API_PREFIX + "{cacheId}/{key}/cancel-removal", counted("cancelCounterRemoval", ctx -> countersHandlers.handleCancelItemRemovalRequest(ctx)));
        post(COUNTERS_API_PREFIX + "{cacheId}", counted("putCounter", ctx -> countersHandlers.handlePutItemRequest(ctx)));
        delete(COUNTERS_API_PREFIX + "{cacheId}/{key}", counted("deleteCounter", ctx -> countersHandlers.handleDeleteItemRequest(ctx)));
        delete(COUNTERS_API_PREFIX + "{cacheId}", counted("deleteCounterCache", ctx -> countersHandlers.handleDeleteCacheRequest(ctx)));
        patch(COUNTERS_API_PREFIX + "{cacheId}", counted("clearCounterCache", ctx -> countersHandlers.handleClearCacheRequest(ctx)));
        get("/api/v1/counters-caches", counted("getCounterCaches", ctx -> countersHandlers.handleGetCachesRequest(ctx)));
        get("/api/v1/counters-stats", counted("getCounterStats", ctx -> countersHandlers.handleGetStatsRequest(ctx)));
    }

    /**
     * Wire up the cluster tools / snapshotting endpoints, which fan out to the clustertools sidecars
     * running alongside each cluster node.
     */
    private void registerClusterToolsRoutes() {
        post("/api/v1/shutdown", ctx -> clusterToolsHandlers.handleShutdownCluster(ctx));
        post("/api/v1/snapshot", ctx -> clusterToolsHandlers.handleTakeSnapshot(ctx));
        post("/api/v1/snapshot-and-purge", ctx -> clusterToolsHandlers.handleSnapshotAndPurge(ctx));
        get("/api/v1/snapshot-info", ctx -> clusterToolsHandlers.handleGetSnapshotInfo(ctx));
        get("/api/v1/aeron-counters", ctx -> clusterToolsHandlers.handleGetAeronCounters(ctx));
    }

    private void registerNearCacheManagementRoutes() {
        get("/api/v1/near/caches", onNearCacheAgentThread(ctx -> nearCacheHandlers.handleGetNearCachesRequest(ctx)));
        post(NEAR_CACHE_API_PREFIX + "{cacheId}", onNearCacheAgentThread(ctx -> nearCacheHandlers.handlePrimeNearCacheRequest(ctx)));
        delete(NEAR_CACHE_API_PREFIX + "{cacheId}", onNearCacheAgentThread(ctx -> nearCacheHandlers.handleStopNearCacheRequest(ctx)));
    }

    private void registerNearCountersManagementRoutes() {
        get("/api/v1/near/counters-caches", onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handleGetNearCachesRequest(ctx)));
        post(NEAR_COUNTERS_API_PREFIX + "{cacheId}", onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handlePrimeNearCacheRequest(ctx)));
        delete(NEAR_COUNTERS_API_PREFIX + "{cacheId}", onNearCacheAgentThread(ctx -> countersNearCacheHandlers.handleStopNearCacheRequest(ctx)));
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

        client = new AeronCacheClusterListener(clientFactory.getBytesCacheResponseDecoder(), clientFactory.getSchemaDetails(),
                SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier, SupplierUtils.bytesSupplier);
        client.setCountersCacheResponseDecoder(clientFactory.getBytesCountersResponseDecoder());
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
     * call, the reconnect coordinator and the route handler objects the registered routes dispatch to.
     */
    private static void wireRequestPipeline(CacheClientFactory clientFactory) {
        var publisherIdleStrategy = HttpIdleStrategies.clusterMessagePublisherIdleStrategy.get();
        var cacheProtocolPublisher = new ClusterMessagePublisher(cache, publisherIdleStrategy, clientFactory.getCacheRequestEncoder());
        var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, publisherIdleStrategy, clientFactory.getCountersRequestEncoder());

        var observingCachePublisher = new ObservingCacheRequestPublisher(cacheProtocolPublisher, new CacheResponseBytesMapObservers<>(false));
        var observingCountersPublisher = new ObservingCacheRequestPublisher<>(countersProtocolPublisher, new CacheResponseBytesMapObservers<>(false));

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

        cacheHandlers = new CacheRouteHandlers(cacheRequestPublisher, jsonCodecs.parser(), jsonCodecs.responses());
        countersHandlers = new CountersRouteHandlers(countersRequestPublisher, jsonCodecs.parser(), jsonCodecs.responses());
        clusterToolsHandlers = new ClusterToolsRouteHandlers(hostArray, clusteredMode, () -> CLUSTER_TOOLS_PORT);
    }

    /**
     * Wire the near cache subscription services and their handlers onto the observing publishers, so cluster
     * callbacks keep the local near cache warm alongside the request/response correlation.
     */
    private static void wireNearCacheSubscriptions(ClusterMessagePublisher cacheProtocolPublisher,
                                                   ClusterMessagePublisher countersProtocolPublisher,
                                                   ObservingCacheRequestPublisher observingCachePublisher,
                                                   ObservingCacheRequestPublisher observingCountersPublisher) {
        subscriptionService = new CacheSubscriptionRequestPublisher(cacheProtocolPublisher, nearCacheManager, "http-near-cache", false,
                new CacheResponseBytesMapObservers<>(false));
        countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersProtocolPublisher, countersNearCacheManager, "http-near-counters", false,
                new CacheResponseBytesMapObservers<>(false));
        subscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        countersSubscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
        subscriptionService.registerMetrics(metrics.registry(), "cache");
        countersSubscriptionService.registerMetrics(metrics.registry(), "counters");
        nearCacheHandlers = new NearCacheRouteHandlers(nearCacheManager, subscriptionService.nearCache(), HttpApplication::getCache, jsonCodecs.responses());
        countersNearCacheHandlers = new CountersNearCacheRouteHandlers(countersNearCacheManager, countersSubscriptionService.nearCache(), HttpApplication::getCache, jsonCodecs.responses());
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
                "AC-Unclustered-requests-listener",
                HttpApplication::onRawConnectionChanged);
    }

    /**
     * Raw backend connectivity callback from {@link ReconnectingAeronCache} (cluster egress thread) or
     * {@link ResponseChannelCacheConnector} (its poller thread).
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
     * Wrap a route handler so each invocation records one {@code aeroncache_operations_total} count
     * tagged with the given operation, giving per-endpoint operation metrics on {@code /prometheus}.
     *
     * @param operation the operation name for the {@code operation} tag.
     * @param delegate  the handler to invoke.
     * @return the wrapped handler.
     */
    private static Route.Handler counted(String operation, Route.Handler delegate) {
        return ctx -> {
            metrics.recordOperation(operation);
            return delegate.apply(ctx);
        };
    }

    /**
     * Wrap a near cache route handler so it runs on the single cache client agent thread. Every near cache
     * touch (reads, priming, stopping) then happens on the one thread that also writes the near cache from
     * egress, so the near cache and its coordinator need no cross-thread synchronisation. The Jooby worker
     * hands the work to the agent and blocks until it completes, so the response is produced on the agent
     * thread and rendered by Jooby once control returns. The handlers only fire-and-forget cluster subscribes
     * (priming), never awaiting a cluster response, so this cannot deadlock the agent against its own egress
     * poll.
     *
     * @param delegate the near cache handler to marshal onto the agent thread.
     * @return the wrapped handler.
     */
    private static Route.Handler onNearCacheAgentThread(Route.Handler delegate) {
        return ctx -> {
            var done = new CompletableFuture<Object>();
            cacheClientExecutor.submit(() -> {
                try {
                    done.complete(delegate.apply(ctx));
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            });
            try {
                return done.join();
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
    public static CacheRequestConsumingPublisher<ReusableBytes, ReusableBytes, ReusableBytes, String, String, String> getCachePublisher() {
        return cacheRequestPublisher;
    }

    /**
     * Handle a request to perform bulk cache operations.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    public static Object handleBulkOpsRequest(Context ctx) {
        try {
            var request = jsonCodecs.parser().parseBulkCacheOps(ctx.body().stream());
            log.info("Got bulk cache ops request {} with {} operations", request.requestId(), request.operations().size());

            var requestId = getRequestId(ctx);
            CompletableFuture<HttpResponse> future = new CompletableFuture<>();
            Consumer<BulkCacheOpsResult<ReusableBytes, ReusableBytes, ReusableBytes>> consumer = HTTPConsumerUtils.getBulkCacheOpsResultConsumer(jsonCodecs.responses(), future, request.requestId());

            HttpApplication.getCachePublisher().sendBulkOperationsRequest(requestId, request, consumer);

            var response = future.get();

            ctx.setResponseCode(HTTPStatusUtils.OK);
            return response;
        } catch (Exception e) {
            String bodyText;
            try {
                bodyText = ctx.body().value();
            } catch (Exception ex) {
                bodyText = "";
            }
            var errorMsg = "Badly formed bulk operation request: " + bodyText;
            log.warn(errorMsg);
            HttpApplication.statsTracker.getTotalErrors().incrementAndGet();
            var badRequest = new RequestErrorResponse(errorMsg, ErrorMessages.CHECK_ALL_VALUES, CacheOperationStatus.ERROR);
            ctx.setResponseCode(HTTPStatusUtils.BAD_REQUEST);
            return badRequest;
        }
    }

    /**
     * Is the application ready to process requests.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    private static Object handleGetReadiness(Context ctx) {
        if (clusterConnected.get()) {
            ctx.setResponseCode(HTTPStatusUtils.SERVICE_READY);
            return "Ready";
        } else {
            ctx.setResponseCode(HTTPStatusUtils.SERVICE_NOT_READY);
            return "Cluster not connected";
        }
    }

    /**
     * Is the application live and running. Liveness reflects process health only: answering this probe at
     * all proves the process is up. Backend cluster connectivity is reported separately by
     * {@link #handleGetReadiness(Context)}, so a backend outage pulls the pod out of the Service rotation
     * (not-ready) without causing kubelet to restart it.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    private static Object handleGetLiveness(Context ctx) {
        ctx.setResponseCode(HTTPStatusUtils.SERVICE_LIVE);
        return "Live";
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
