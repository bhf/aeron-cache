package com.bhf.aeroncache.gateway.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;

import com.bhf.aeroncache.gateway.services.near.GatewayNearCacheCoordinator;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.gateway.config.GatewayIdleStrategies;
import com.bhf.aeroncache.gateway.metrics.AeronCounterGatewayMetrics;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.cache.AeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.CacheClientAgent;
import com.bhf.aeroncache.services.cache.RingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cache.impl.RBCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.RBCountersRequestPublisher;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.transport.TransportMedia;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.RingBufferUtils;

import io.aeron.Aeron;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import lombok.extern.log4j.Log4j2;

/**
 * Entry point for the Aeron gateway.
 * <p>
 * The gateway exposes the full cache/counter command surface (as offered by the HTTP
 * server) plus streaming subscriptions (as offered by the websocket/SSE servers) over
 * Aeron transport. Clients connect over an Aeron request channel and receive responses
 * and streaming updates over Aeron response channels ({@code control-mode=response}),
 * giving a single low latency, bidirectional endpoint.
 * <p>
 * Two agents run:
 * <ul>
 *     <li>{@link CacheClientAgent} - drains the request ring buffer and talks to the cluster.</li>
 *     <li>{@link GatewayIngressAgent} - the client facing Aeron endpoint.</li>
 * </ul>
 * A small HTTP server exposes liveness/readiness/prometheus for orchestration.
 */
@Log4j2
public class GatewayApplication {

    public static final String PROMETHEUS_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final String LIVENESS = "/liveness/";
    private static final String READINESS = "/readiness/";
    private static final String NEAR_CACHES_API = "/api/v1/near/caches";
    private static final String NEAR_CACHE_API_PREFIX = "/api/v1/near/cache/";
    private static final String NEAR_COUNTERS_CACHES_API = "/api/v1/near/counters-caches";
    private static final String NEAR_COUNTERS_API_PREFIX = "/api/v1/near/counters/";

    /** Session id for the internal near cache subscription on the gateway's regular caches. */
    private static final String NEAR_CACHE_SESSION_ID = "gateway-near-cache";
    /** Session id for the internal near cache subscription on the gateway's counter caches. */
    private static final String NEAR_COUNTERS_CACHE_SESSION_ID = "gateway-counters-near-cache";

    private static final int DEFAULT_HTTP_PORT = 7073;
    private static final int DEFAULT_REQUEST_PORT = 7075;
    private static final int DEFAULT_RESPONSE_CONTROL_PORT = 7076;
    private static final int REQUEST_STREAM_ID = 100;
    private static final int RESPONSE_STREAM_ID = 101;

    private static final AtomicBoolean clusterConnected = new AtomicBoolean(false);
    private static NearCacheReconnectCoordinator coordinator;
    public static final int TERM_SIZE_MULTIPLE = 4;

    private static AeronCache cache;
    private static AeronCacheClusterListener client;
    private static GatewaySubscriptionPublisher cacheSubs;
    private static GatewaySubscriptionPublisher countersSubs;
    private static NearCacheManager<Object> nearCacheManager;
    private static NearCacheManager<Object> countersNearCacheManager;
    private static boolean nearCacheEnabled;
    private static MediaDriver mediaDriver;
    private static Aeron gatewayAeron;
    private static AgentRunner clusterAgentRunner;
    private static AgentRunner ingressAgentRunner;
    private static GatewayIngressAgent ingressAgent;
    private static boolean clusteredMode;

    private static String gatewayAeronDirectoryName;

    public static int BOUND_PORT;

    public static void main(String[] args) {
        BOUND_PORT = start(DEFAULT_HTTP_PORT);
    }

    public static String gatewayAeronDirectoryName() {
        return gatewayAeronDirectoryName;
    }

    /**
     * Start the gateway, resolving the clustered/unclustered mode from the {@code CACHE_MODE}
     * environment variable ({@code RAFT} or unset => clustered, anything else => ephemeral).
     *
     * @param httpPort the HTTP health server port (0 to bind an ephemeral port).
     * @return the bound HTTP health server port.
     */
    public static int start(int httpPort) {
        var cacheMode = System.getenv("CACHE_MODE");
        boolean useClusteredMode = cacheMode == null || cacheMode.equalsIgnoreCase("RAFT");
        log.info("Cache mode: {}, clustered: {}", cacheMode, useClusteredMode);
        return start(httpPort, useClusteredMode);
    }

    /**
     * Start the gateway against either a RAFT cluster or an unclustered (ephemeral) cache.
     *
     * @param httpPort         the HTTP health server port (0 to bind an ephemeral port).
     * @param useClusteredMode {@code true} to connect to a RAFT cluster, {@code false} for an ephemeral cache.
     * @return the bound HTTP health server port.
     */
    public static int start(int httpPort, boolean useClusteredMode) {
        return start(httpPort, useClusteredMode,
                Boolean.parseBoolean(System.getenv().getOrDefault("NEAR_CACHE_ENABLED", "false")));
    }

    /**
     * Start the gateway with the near cache explicitly enabled or disabled, overriding the
     * {@code NEAR_CACHE_ENABLED} environment variable.
     *
     * @param httpPort          the HTTP health server port (0 to bind an ephemeral port).
     * @param useClusteredMode  {@code true} to connect to a RAFT cluster, {@code false} for an ephemeral cache.
     * @param nearCacheEnabledOverride whether the near cache is enabled, regardless of {@code NEAR_CACHE_ENABLED}.
     * @return the bound HTTP health server port.
     */
    public static int start(int httpPort, boolean useClusteredMode, boolean nearCacheEnabledOverride) {
        log.info("Starting Aeron gateway");

        nearCacheEnabled = nearCacheEnabledOverride;
        log.info("Near cache hydration enabled: {}", nearCacheEnabled);
        nearCacheManager = nearCacheEnabled ? newNearCacheManager() : null;
        countersNearCacheManager = nearCacheEnabled ? newNearCacheManager() : null;

        var app = startHTTPServer(httpPort);

        try {
            ManyToOneRingBuffer rb = RingBufferUtils.buildRingbuffer(ClusterUtils.getConfiguredTermLength(16777216* TERM_SIZE_MULTIPLE));

            CacheClientFactory clientFactory = getCacheClientFactory();
            var cacheRequestEncoder = clientFactory.getCacheRequestEncoder();
            var responseDecoder = clientFactory.getCacheResponseDecoder();
            var schemaDetailsProvider = clientFactory.getSchemaDetails();
            var indexSupplier = clientFactory.getIndexSupplier();
            var keySupplier = clientFactory.getKeySupplier();
            var valueSupplier = clientFactory.getValueSupplier();
            var countersResponseDecoder = clientFactory.getCountersResponseDecoder();
            var countersRequestEncoder = clientFactory.getCountersRequestEncoder();

            CacheRequestPublisher rbPublisher = new RBCacheRequestPublisher(rb);
            cacheSubs = new GatewaySubscriptionPublisher(rbPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID);

            CacheRequestPublisher<String, String, Long> countersRbPublisher = new RBCountersRequestPublisher(rb);
            countersSubs = new GatewaySubscriptionPublisher(countersRbPublisher, countersNearCacheManager, NEAR_COUNTERS_CACHE_SESSION_ID);

            client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
            client.setCacheResultsCallbacks(cacheSubs);
            client.setCountersResultsCallbacks(countersSubs);
            client.setCountersCacheResponseDecoder(countersResponseDecoder);

            coordinator = new NearCacheReconnectCoordinator(
                    List.<NearCacheReprimer>of(cacheSubs.nearCache(), countersSubs.nearCache()),
                    GatewayApplication::onReadyChanged,
                    NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);

            // The near cache management routes need the subscription publishers, which are created after the
            // HTTP health server is started, so they are registered on the running server here (Javalin
            // supports adding routes after start), mirroring the WS/SSE interfaces.
            if (nearCacheEnabled) {
                setupNearCacheManagementRoutes(app);
            }

            var allHosts = System.getenv("CLUSTER_ADDRESSES");
            log.info("CLUSTER_ADDRESSES={}", allHosts);

            var egressIP = DNSUtils.getThisHostName();
            var hostArray = allHosts != null ? List.of(allHosts.split(",")) : List.of("localhost");
            var ingressEndpoints = ClusterUtils.ingressEndpoints(hostArray);

            log.info("Awaiting DNS resolution");
            for (int i = 0; i < hostArray.size(); i++) {
                DNSUtils.awaitDnsResolution(hostArray, i);
            }

            var launchEmbeddedStr = System.getenv("LAUNCH_EMBEDDED");
            boolean launchEmbedded = launchEmbeddedStr == null || Boolean.parseBoolean(launchEmbeddedStr);
            if (launchEmbedded) {
                final String configuredDir = System.getenv("AERON_DIR");
                mediaDriver = (configuredDir != null && !configuredDir.isBlank())
                        ? ClusterUtils.launchEmbeddedMediaDriver(configuredDir)
                        : ClusterUtils.launchEmbeddedMediaDriver();
            }

            final Aeron.Context aeronCtx = new Aeron.Context();
            final String aeronDir;
            if (launchEmbedded) {
                aeronDir = mediaDriver.aeronDirectoryName();
            } else {
                aeronDir = System.getenv("AERON_DIR");
            }
            if (aeronDir != null) {
                aeronCtx.aeronDirectoryName(aeronDir);
            }
            gatewayAeronDirectoryName = aeronCtx.aeronDirectoryName();

            clusteredMode = useClusteredMode;
            log.info("Clustered mode: {}", clusteredMode);

            if (clusteredMode) {
                buildClusterConnection(egressIP, ingressEndpoints, aeronCtx.aeronDirectoryName());
            } else {
                final Aeron aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(aeronCtx.aeronDirectoryName()));
                buildUnclusteredConnection(aeron);
            }

            var clusterClientAgentIdleStrategy = clusteredMode ? GatewayIdleStrategies.clusterClientAgentIdleStrategy.get() : GatewayIdleStrategies.unclusteredIdleStrategy.get();
            var clusterMessagePublisherIdleStrategy = clusteredMode ? GatewayIdleStrategies.clusterMessagePublisherIdleStrategy.get() : GatewayIdleStrategies.unclusteredIdleStrategy.get();
            var agentRunnerIdleStrategy = clusteredMode ? GatewayIdleStrategies.agentRunnerIdleStrategy.get() : GatewayIdleStrategies.unclusteredIdleStrategy.get();

            var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, clusterMessagePublisherIdleStrategy, countersRequestEncoder);
            var inboundRequestSource = new RingBufferInboundCacheRequestSource(rb,
                    new ClusterMessagePublisher(cache, clusterMessagePublisherIdleStrategy, cacheRequestEncoder),
                    countersProtocolPublisher);
            var agent = new CacheClientAgent(cache, inboundRequestSource, clusterClientAgentIdleStrategy,
                    "AeronCache-CacheClient-Agent", true, true);

            clusterAgentRunner = new AgentRunner(agentRunnerIdleStrategy, new RethrowingErrorHandler(), null, agent);
            AgentRunner.startOnThread(clusterAgentRunner);

            startIngress(aeronCtx.aeronDirectoryName());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        log.info("Started Aeron gateway HTTP health server on port {}", app.port());
        return app.port();
    }

    private static void startIngress(String aeronDir) {
        gatewayAeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(aeronDir));

        var media = TransportMedia.fromEnv();
        var requestEndpoint = envOrDefault("GATEWAY_REQUEST_ENDPOINT", "0.0.0.0:" + DEFAULT_REQUEST_PORT);
        var responseControlEndpoint = envOrDefault("GATEWAY_RESPONSE_CONTROL_ENDPOINT",
                DNSUtils.getThisHostName() + ":" + DEFAULT_RESPONSE_CONTROL_PORT);

        var egressWriter = new GatewayResponseWriter();
        var gatewayMetrics = new AeronCounterGatewayMetrics(gatewayAeron, DNSUtils.getThisHostName());
        // Publish the subscription gauges per cache domain; registers and zeroes them on this thread
        // before the ingress agent starts.
        cacheSubs.setMetrics(gatewayMetrics, "cache");
        countersSubs.setMetrics(gatewayMetrics, "counters");
        ingressAgent = new GatewayIngressAgent(gatewayAeron, media, requestEndpoint, responseControlEndpoint,
                REQUEST_STREAM_ID, RESPONSE_STREAM_ID, cache, cacheSubs, countersSubs,
                nearCacheManager, countersNearCacheManager, egressWriter,
                gatewayMetrics);

        ingressAgent.onClusterConnectionChanged(clusterConnected.get());

        if (media.isIpc()) {
            log.info("Gateway ingress transport media IPC (endpoints ignored; client must share this media driver)");
        } else {
            log.info("Gateway ingress transport media UDP, request endpoint {}, response control endpoint {}",
                    requestEndpoint, responseControlEndpoint);
        }
        ingressAgentRunner = new AgentRunner(GatewayIdleStrategies.ingressAgentIdleStrategy.get(),
                new RethrowingErrorHandler(), null, ingressAgent);
        AgentRunner.startOnThread(ingressAgentRunner);
    }

    private static <V> NearCacheManager<V> newNearCacheManager() {
        return ServiceLoader.load(NearCacheManagerFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No NearCacheManagerFactory found."))
                .createNearCacheManager();
    }

    private static CacheClientFactory getCacheClientFactory() {
        ServiceLoader<CacheClientFactory> service = ServiceLoader.load(CacheClientFactory.class);
        Optional<CacheClientFactory> first = service.findFirst();
        return first.orElseThrow(() -> new IllegalStateException("No CacheClientFactory found."));
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, client,
                "GatewayClient", aeronDirectory, GatewayApplication::onRawConnectionChanged);
        reconnectingCache.connect();
        cache = reconnectingCache;
    }

    /**
     * Raw backend connectivity callback from {@link ReconnectingAeronCache}, on the cluster egress thread.
     * Routed through the reconnect coordinator, which clears/re-primes the near cache and decides when the
     * gateway becomes ready again (see {@link #onReadyChanged(boolean)}). On the very first connect, before
     * {@code cache} is assigned, there is nothing to re-prime so the coordinator marks ready immediately.
     *
     * @param connected whether the backend cluster connection is now up.
     */
    private static void onRawConnectionChanged(boolean connected) {
        coordinator.onConnectionChanged(cache, connected);
    }

    /**
     * React to a change in readiness.
     *
     * @param ready whether the gateway is ready to serve.
     */
    private static void onReadyChanged(boolean ready) {
        clusterConnected.set(ready);
        final GatewayIngressAgent agent = ingressAgent;
        if (agent != null) {
            agent.onClusterConnectionChanged(ready);
        }
    }

    private static void buildUnclusteredConnection(Aeron aeron) {
        final AeronCacheClusterListener egressListener = client;
        final FragmentHandler egressFragmentHandler = (buffer, offset, length, header)
                -> egressListener.onMessage(header.sessionId(), System.currentTimeMillis(), buffer, offset, length, header);

        cache = ResponseChannelCacheConnector.connect(aeron,
                ResponseChannelCacheConnector.requestEndpoint(),
                ResponseChannelCacheConnector.requestStreamId(),
                ResponseChannelCacheConnector.responseControlEndpoint(),
                ResponseChannelCacheConnector.responseStreamId(),
                egressFragmentHandler,
                GatewayIdleStrategies.unclusteredIdleStrategy.get(),
                aeron.context().idleStrategy(),
                "AC-Unclustered-requests-listener");

        onRawConnectionChanged(true);
    }

    private static Javalin startHTTPServer(int port) {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().commonTags("application", "aeron-cache-gateway");

        return Javalin.create()
                .get(LIVENESS, ctx -> ctx.status(200).result("OK"))
                .get(READINESS, ctx -> {
                    if (cache != null && cache.isConnected() && clusterConnected.get()) {
                        ctx.status(200).result("READY");
                    } else {
                        ctx.status(503).result("NOT_READY");
                    }
                })
                .get("/prometheus", ctx -> ctx.contentType(PROMETHEUS_CONTENT_TYPE).result(registry.scrape()))
                .start(port);
    }

    private static String envOrDefault(String name, String defaultValue) {
        var value = System.getenv(name);
        return value == null || value.isEmpty() ? defaultValue : value;
    }

    /**
     * Register the HTTP management routes for the near cache on the gateway's health server: list the warm
     * caches and stop near caching a cache. Only registered when the near cache is enabled. Mirrors the
     * WS/SSE interfaces, whose near cache management also lives on their HTTP server.
     *
     * @param app The Javalin health server.
     */
    private static void setupNearCacheManagementRoutes(Javalin app) {
        app.get(NEAR_CACHES_API, ctx -> handleGetNearCaches(ctx, cacheSubs.nearCache()))
                .post(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> handlePrimeNearCache(ctx, cacheSubs.nearCache()))
                .delete(NEAR_CACHE_API_PREFIX + "{cacheId}", ctx -> handleStopNearCache(ctx, cacheSubs.nearCache()))
                .get(NEAR_COUNTERS_CACHES_API, ctx -> handleGetNearCaches(ctx, countersSubs.nearCache()))
                .post(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> handlePrimeNearCache(ctx, countersSubs.nearCache()))
                .delete(NEAR_COUNTERS_API_PREFIX + "{cacheId}", ctx -> handleStopNearCache(ctx, countersSubs.nearCache()));
    }

    /**
     * List the caches currently kept warm in the given near cache, with their local item counts.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to list.
     */
    private static void handleGetNearCaches(Context ctx, GatewayNearCacheCoordinator nearCache) {
        log.info("Got request to list warm near caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCache.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCache.nearCacheItemCount(cacheId)));
        }
        ctx.status(200);
        ctx.json(warmCaches);
    }

    /**
     * Stop near caching a cache: drop the internal subscription and remove the local copy. Active client
     * subscriptions are not affected.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to stop caching the cache in.
     */
    private static void handleStopNearCache(Context ctx, GatewayNearCacheCoordinator nearCache) {
        var cacheId = ctx.pathParam("cacheId");
        log.info("Got request to stop near caching cacheId {}", cacheId);
        var wasCached = nearCache.stopNearCaching(cache, cacheId);
        ctx.status(200);
        ctx.json(new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS));
    }

    /**
     * Prime a cache in the given near cache: start the internal near cache subscription
     * (requesting a snapshot) so the local copy is warmed up front, before any hydrating client
     * subscription arrives. Idempotent - priming a cache that is already warm succeeds with
     * {@code wasAlreadyWarm=true} and does not re-subscribe.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to prime.
     */
    private static void handlePrimeNearCache(Context ctx, GatewayNearCacheCoordinator nearCache) {
        var cacheId = ctx.pathParam("cacheId");
        log.info("Got request to prime near caching cacheId {}", cacheId);
        var primed = nearCache.primeNearCache(cache, cacheId);
        ctx.status(200);
        ctx.json(new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS));
    }
}
