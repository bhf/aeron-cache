package com.bhf.aeroncache.gateway.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.bhf.aeroncache.gateway.services.near.GatewayNearCacheCoordinator;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import org.agrona.concurrent.AgentRunner;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.gateway.config.GatewayIdleStrategies;
import com.bhf.aeroncache.gateway.metrics.AeronCounterGatewayMetrics;
import com.bhf.aeroncache.http.gatewayinfo.GatewayInfoFactory;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.GatewayAeronApiInfo;
import com.bhf.aeroncache.http.responses.GatewayApiInfo;
import com.bhf.aeroncache.http.responses.GatewayInfo;
import com.bhf.aeroncache.http.responses.GatewayType;
import com.bhf.aeroncache.http.responses.PrimeNearCacheResponse;
import com.bhf.aeroncache.http.responses.StopNearCacheResponse;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.ReconnectingAeronCache;
import com.bhf.aeroncache.services.near.NearCacheReconnectCoordinator;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.handlers.NoOpClusterSessionEventHandler;
import com.bhf.aeroncache.services.cache.AeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.utils.SupplierUtils;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.transport.TransportMedia;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.RingBufferUtils;

import io.aeron.Aeron;
import io.aeron.RethrowingErrorHandler;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import io.jooby.Context;
import io.jooby.Jooby;
import io.jooby.Route;
import io.jooby.RouterOptions;
import io.jooby.ServerOptions;
import io.jooby.jackson.JacksonModule;
import io.jooby.netty.NettyServer;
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
 * A single {@link GatewayAgent} runs: it polls the client-facing Aeron endpoint ({@link GatewayIngressAgent}),
 * talks to the backend, and decodes backend responses off a response ring buffer, so one thread owns the near
 * cache, the response observers and the subscription fan-out map. A small HTTP server exposes
 * liveness/readiness/prometheus for orchestration.
 */
@Log4j2
public class GatewayApplication extends Jooby {

    public static final String PROMETHEUS_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    // Registered slash-less: Jooby will not match a request against a route pattern ending in "/" even with
    // ignoreTrailingSlash set, whereas a slash-less route matches both "/liveness" and the "/liveness/" form
    // the container health probes use.
    private static final String LIVENESS = "/liveness";
    private static final String READINESS = "/readiness";
    private static final String GATEWAY_INFO = "/gatewayInfo";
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
    /** Most egress response messages decoded off the response ring buffer per duty cycle. */
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
    /** Capacity of the control-plane command queue (HTTP near-cache management, reconnect). */
    private static final int CONTROL_QUEUE_CAPACITY = 64 * 1024;

    private static AeronCache cache;
    private static AeronCacheClusterListener client;
    private static GatewaySubscriptionPublisher cacheSubs;
    private static GatewaySubscriptionPublisher countersSubs;
    private static NearCacheManager<Object> nearCacheManager;
    private static NearCacheManager<Object> countersNearCacheManager;
    private static boolean nearCacheEnabled;
    private static MediaDriver mediaDriver;
    private static Aeron gatewayAeron;
    // The single gateway agent: one thread owns ingress decode, backend request/egress and the response ring
    // buffer decode, so the near cache, observers and subscription maps are single-writer.
    private static RingBufferAeronCacheClusterListener egressListener;
    private static ResponseRingBufferSource responseRingBufferSource;
    private static CacheClientExecutor controlExecutor;
    private static AgentRunner gatewayAgentRunner;
    private static GatewayIngressAgent ingressAgent;
    private static boolean clusteredMode;

    private static String gatewayAeronDirectoryName;

    public static int BOUND_PORT;
    /** The static gateway info payload, built lazily on first request and cached for the process lifetime. */
    private static volatile GatewayInfo gatewayInfo;
    /** The Micrometer registry backing {@code /prometheus}, built before the server bootstraps. */
    private static PrometheusMeterRegistry metricsRegistry;

    /**
     * Register every route on the embedded health/admin server. Jooby registers all routes before the
     * server starts, so the near-cache management routes (reachable only when the near cache is enabled) are
     * registered here up front rather than added to a running server after the pipeline is wired as the
     * Javalin server did. Each near-cache route is guarded so it answers 503 until the near-cache pipeline is
     * live, then dispatches on the gateway agent thread (the single near-cache writer). Liveness, readiness,
     * prometheus and gateway info read only state available from startup. {@code nearCacheEnabled} and
     * {@code metricsRegistry} are set before this instance is constructed (see {@link #startHTTPServer(int)}).
     */
    {
        setRouterOptions(new RouterOptions().setIgnoreTrailingSlash(true));
        install(new JacksonModule());

        get(LIVENESS, ctx -> {
            ctx.setResponseCode(200);
            return "OK";
        });
        get(READINESS, ctx -> {
            if (cache != null && cache.isConnected() && clusterConnected.get()) {
                ctx.setResponseCode(200);
                return "READY";
            }
            ctx.setResponseCode(503);
            return "NOT_READY";
        });
        get("/prometheus", ctx -> {
            ctx.setResponseType(PROMETHEUS_CONTENT_TYPE);
            return metricsRegistry.scrape();
        });
        get(GATEWAY_INFO, ctx -> gatewayInfo());

        if (nearCacheEnabled) {
            get(NEAR_CACHES_API, onAgentThread(ctx -> handleGetNearCaches(ctx, cacheSubs.nearCache())));
            post(NEAR_CACHE_API_PREFIX + "{cacheId}", onAgentThread(ctx -> handlePrimeNearCache(ctx, cacheSubs.nearCache())));
            delete(NEAR_CACHE_API_PREFIX + "{cacheId}", onAgentThread(ctx -> handleStopNearCache(ctx, cacheSubs.nearCache())));
            get(NEAR_COUNTERS_CACHES_API, onAgentThread(ctx -> handleGetNearCaches(ctx, countersSubs.nearCache())));
            post(NEAR_COUNTERS_API_PREFIX + "{cacheId}", onAgentThread(ctx -> handlePrimeNearCache(ctx, countersSubs.nearCache())));
            delete(NEAR_COUNTERS_API_PREFIX + "{cacheId}", onAgentThread(ctx -> handleStopNearCache(ctx, countersSubs.nearCache())));
        }
    }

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

        var boundPort = startHTTPServer(httpPort);

        try {
            CacheClientFactory clientFactory = getCacheClientFactory();
            var cacheRequestEncoder = clientFactory.getCacheRequestEncoder();
            var schemaDetailsProvider = clientFactory.getSchemaDetails();
            var countersRequestEncoder = clientFactory.getCountersRequestEncoder();

            // The Aeron gateway decodes cluster responses into buffer-backed ReusableBytes result fields (zero-copy
            // wrap, no intermediate String). Only this gateway opts into bytes (via the factory's bytes decoders,
            // which keeps the impl runtime-only on the classpath); the shared factory still serves ReusableString to
            // the other transports through its default String decoders.
            var responseDecoder = clientFactory.getBytesCacheResponseDecoder();
            var countersResponseDecoder = clientFactory.getBytesCountersResponseDecoder();
            var indexSupplier = SupplierUtils.bytesSupplier;
            var keySupplier = SupplierUtils.bytesSupplier;
            var valueSupplier = SupplierUtils.bytesSupplier;

            clusteredMode = useClusteredMode;
            log.info("Clustered mode: {}", clusteredMode);

            var clusterMessagePublisherIdleStrategy = clusteredMode ? GatewayIdleStrategies.clusterMessagePublisherIdleStrategy.get() : GatewayIdleStrategies.unclusteredIdleStrategy.get();
            var egressListenerIdleStrategy = clusteredMode ? GatewayIdleStrategies.clusterClientAgentIdleStrategy.get() : GatewayIdleStrategies.unclusteredIdleStrategy.get();

            // The response ring buffer: raw egress frames are copied in by the egress listener (on this agent's
            // pollEgress when clustered, on the ephemeral connector's own thread otherwise) and decoded off it on
            // the single gateway agent thread, so observers and the near cache stay single-writer in both modes.
            var responseRb = RingBufferUtils.buildRingbuffer(ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));
            egressListener = new RingBufferAeronCacheClusterListener(new NoOpClusterSessionEventHandler(), responseRb,
                    egressListenerIdleStrategy);

            client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
            client.setCountersCacheResponseDecoder(countersResponseDecoder);
            responseRingBufferSource = new ResponseRingBufferSource(responseRb, client, MAX_RESPONSES_PER_CYCLE);

            controlExecutor = new CacheClientExecutor(CONTROL_QUEUE_CAPACITY);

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

            if (clusteredMode) {
                buildClusterConnection(egressIP, ingressEndpoints, aeronCtx.aeronDirectoryName());
            } else {
                final Aeron aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(aeronCtx.aeronDirectoryName()));
                buildUnclusteredConnection(aeron);
            }

            // The subscription publishers talk to the backend directly on the agent thread (no request ring
            // buffer: the agent decodes a request, registers its observer and offers it to the backend all on one
            // thread), so they are built after the connection and wrap the cluster message publishers. They own a
            // non-concurrent observer store, subscription map and near cache since one thread owns every access.
            var cacheProtocolPublisher = new ClusterMessagePublisher(cache, clusterMessagePublisherIdleStrategy, cacheRequestEncoder);
            var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, clusterMessagePublisherIdleStrategy, countersRequestEncoder);

            cacheSubs = new GatewaySubscriptionPublisher(cacheProtocolPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID, false);
            countersSubs = new GatewaySubscriptionPublisher(countersProtocolPublisher, countersNearCacheManager, NEAR_COUNTERS_CACHE_SESSION_ID, false);

            client.setCacheResultsCallbacks(cacheSubs);
            client.setCountersResultsCallbacks(countersSubs);

            coordinator = new NearCacheReconnectCoordinator(
                    List.<NearCacheReprimer>of(cacheSubs.nearCache(), countersSubs.nearCache()),
                    GatewayApplication::onReadyChanged,
                    NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);

            // The near cache management routes were registered up front in the instance initializer (Jooby
            // registers all routes before the server starts, unlike Javalin); they stay guarded with 503 until
            // the subscription publishers wired here are live, then dispatch on the gateway agent thread.
            startIngress(aeronCtx.aeronDirectoryName());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        BOUND_PORT = boundPort;
        log.info("Started Aeron gateway HTTP health server on port {}", BOUND_PORT);
        return BOUND_PORT;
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
        // before the gateway agent starts.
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

        // The single gateway agent owns ingress decode, backend request/egress and response-buffer decode.
        // Egress is polled here only when clustered (the ephemeral connector's own thread fills the response
        // ring buffer; its pollEgress and keep-alive are no-ops), so both are gated on clustered mode.
        var agent = new GatewayAgent(ingressAgent, cache, responseRingBufferSource, controlExecutor,
                clusteredMode, clusteredMode);
        var agentRunnerIdleStrategy = clusteredMode
                ? GatewayIdleStrategies.agentRunnerIdleStrategy.get()
                : GatewayIdleStrategies.unclusteredIdleStrategy.get();
        gatewayAgentRunner = new AgentRunner(agentRunnerIdleStrategy, new RethrowingErrorHandler(), null, agent);
        AgentRunner.startOnThread(gatewayAgentRunner);
    }

    private static <V> NearCacheManager<V> newNearCacheManager() {
        // The single gateway agent thread owns every near cache access, so it is created non-concurrent.
        //
        // Byte-keyed by default: the single-threaded agent then serves near-cache point reads from byte-views over
        // the inbound frame without decoding cacheId/key or re-encoding the value through a String. Set
        // NEAR_CACHE_BYTES_KEYED=false to fall back to the String-keyed manager (e.g. for an A/B of the saving).
        final boolean bytesKeyed = Boolean.parseBoolean(
                System.getenv().getOrDefault("NEAR_CACHE_BYTES_KEYED", "true"));
        final NearCacheManagerFactory factory = ServiceLoader.load(NearCacheManagerFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No NearCacheManagerFactory found."));
        return bytesKeyed ? factory.createBytesKeyedNearCacheManager(false) : factory.createNearCacheManager(false);
    }

    private static CacheClientFactory getCacheClientFactory() {
        ServiceLoader<CacheClientFactory> service = ServiceLoader.load(CacheClientFactory.class);
        Optional<CacheClientFactory> first = service.findFirst();
        return first.orElseThrow(() -> new IllegalStateException("No CacheClientFactory found."));
    }

    private static void buildClusterConnection(String egressIP, String ingressEndpoints, String aeronDirectory) {
        // The egress listener copies raw response frames into the response ring buffer; the gateway agent decodes
        // them off it (via pollEgress on the agent thread), so the near cache is written only on the agent.
        ReconnectingAeronCache reconnectingCache = new ReconnectingAeronCache(egressIP, ingressEndpoints, egressListener,
                "GatewayClient", aeronDirectory, GatewayApplication::onRawConnectionChanged);
        reconnectingCache.connect();
        cache = reconnectingCache;
    }

    /**
     * Raw backend connectivity callback from the backend connection, which may fire on the cluster egress thread,
     * the Aeron conductor thread or the bootstrap thread. Marshalled onto the gateway agent thread (the single
     * near-cache writer) via the control queue, so clearing and re-priming the near cache never races the agent.
     * The reconnect coordinator decides when the gateway becomes ready again (see {@link #onReadyChanged(boolean)}).
     * On the first connect there are no warm caches to re-prime, so the coordinator just marks ready; the
     * {@code coordinator} field is read when the command runs, by when it is assigned.
     *
     * @param connected whether the backend cluster connection is now up.
     */
    private static void onRawConnectionChanged(boolean connected) {
        controlExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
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
        // Copy raw egress frames into the response ring buffer on this connector's own poller thread; the gateway
        // agent decodes them off the buffer, so near-cache writes land on the agent thread, not here.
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

    /**
     * Build the Micrometer registry backing {@code /prometheus} and start the embedded Jooby health/admin
     * server on Netty. The routes themselves are registered in the instance initializer (Jooby registers all
     * routes before the server starts); this just wires the registry and bootstraps the server.
     *
     * @param port the HTTP port to bind, or 0 for an ephemeral port.
     * @return the bound port.
     */
    private static int startHTTPServer(int port) {
        metricsRegistry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        metricsRegistry.config().commonTags("application", "aeron-cache-gateway");

        var serverOptions = new ServerOptions().setPort(port);
        var nettyServer = new NettyServer(serverOptions);
        runApp(new String[]{}, nettyServer, GatewayApplication::new);
        return serverOptions.getPort();
    }

    private static String envOrDefault(String name, String defaultValue) {
        var value = System.getenv(name);
        return value == null || value.isEmpty() ? defaultValue : value;
    }

    /**
     * The static gateway info for this interface, built once from configuration already resolved at startup
     * and cached. The client-facing surface here is Aeron, not HTTP, so the API block carries the ingress
     * request/response endpoints, stream ids and transport media (endpoints are omitted for IPC media). The
     * {@code boundPort} is this HTTP health server's port, where {@code /gatewayInfo} itself is served.
     *
     * @return the gateway info.
     */
    private static GatewayInfo gatewayInfo() {
        var info = gatewayInfo;
        if (info == null) {
            var media = TransportMedia.fromEnv();
            var requestEndpoint = media.isIpc() ? null
                    : envOrDefault("GATEWAY_REQUEST_ENDPOINT", "0.0.0.0:" + DEFAULT_REQUEST_PORT);
            var responseControlEndpoint = media.isIpc() ? null
                    : envOrDefault("GATEWAY_RESPONSE_CONTROL_ENDPOINT", DNSUtils.getThisHostName() + ":" + DEFAULT_RESPONSE_CONTROL_PORT);
            var aeron = new GatewayAeronApiInfo(requestEndpoint, responseControlEndpoint,
                    REQUEST_STREAM_ID, RESPONSE_STREAM_ID, media.name());
            var capabilities = nearCacheEnabled ? List.of("nearCache") : List.<String>of();
            var api = new GatewayApiInfo(GatewayType.AERON.protocol(), BOUND_PORT, List.of(), capabilities, aeron);
            info = GatewayInfoFactory.build(GatewayType.AERON, clusteredMode, nearCacheEnabled, api);
            gatewayInfo = info;
        }
        return info;
    }

    /**
     * Wrap a near-cache management handler so it runs on the gateway agent thread (the single near-cache
     * writer) via the control queue, blocking the Jooby worker until it completes and returning the handler's
     * rendered result. The near-cache routes are registered up front but the subscription publishers they use
     * are wired later, so the wrapper first answers 503 while the pipeline is not yet live. Safe from deadlock:
     * these handlers only read the local near cache or fire-and-forget backend subscribes/unsubscribes, never
     * awaiting a backend response.
     *
     * @param delegate the near cache handler to marshal onto the agent thread.
     * @return the wrapped handler.
     */
    private static Route.Handler onAgentThread(Route.Handler delegate) {
        return ctx -> {
            if (controlExecutor == null || cacheSubs == null || countersSubs == null) {
                ctx.setResponseCode(503);
                return "NOT_READY";
            }
            var done = new CompletableFuture<Object>();
            controlExecutor.submit(() -> {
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
     * List the caches currently kept warm in the given near cache, with their local item counts.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to list.
     * @return the warm cache list.
     */
    private static Object handleGetNearCaches(Context ctx, GatewayNearCacheCoordinator nearCache) {
        log.info("Got request to list warm near caches");
        List<CacheDetails> warmCaches = new ArrayList<>();
        for (var cacheId : nearCache.warmNearCaches()) {
            warmCaches.add(new CacheDetails(cacheId, nearCache.nearCacheItemCount(cacheId)));
        }
        ctx.setResponseCode(200);
        return warmCaches;
    }

    /**
     * Stop near caching a cache: drop the internal subscription and remove the local copy. Active client
     * subscriptions are not affected.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to stop caching the cache in.
     * @return the stop near cache response.
     */
    private static Object handleStopNearCache(Context ctx, GatewayNearCacheCoordinator nearCache) {
        var cacheId = ctx.path("cacheId").value();
        log.info("Got request to stop near caching cacheId {}", cacheId);
        var wasCached = nearCache.stopNearCaching(cache, cacheId);
        ctx.setResponseCode(200);
        return new StopNearCacheResponse(cacheId, wasCached, CacheOperationStatus.SUCCESS);
    }

    /**
     * Prime a cache in the given near cache: start the internal near cache subscription
     * (requesting a snapshot) so the local copy is warmed up front, before any hydrating client
     * subscription arrives. Idempotent - priming a cache that is already warm succeeds with
     * {@code wasAlreadyWarm=true} and does not re-subscribe.
     *
     * @param ctx       The context.
     * @param nearCache The near cache to prime.
     * @return the prime near cache response.
     */
    private static Object handlePrimeNearCache(Context ctx, GatewayNearCacheCoordinator nearCache) {
        var cacheId = ctx.path("cacheId").value();
        log.info("Got request to prime near caching cacheId {}", cacheId);
        var primed = nearCache.primeNearCache(cache, cacheId);
        ctx.setResponseCode(200);
        return new PrimeNearCacheResponse(cacheId, !primed, CacheOperationStatus.SUCCESS);
    }
}
