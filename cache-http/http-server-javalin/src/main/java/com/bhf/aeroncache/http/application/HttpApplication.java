package com.bhf.aeroncache.http.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.cache.ResponseChannelCacheConnector;
import com.bhf.aeroncache.http.config.HttpIdleStrategies;
import com.bhf.aeroncache.http.handlers.CacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersNearCacheRouteHandlers;
import com.bhf.aeroncache.http.handlers.CountersRouteHandlers;
import com.bhf.aeroncache.http.handlers.HTTPConsumerUtils;
import com.bhf.aeroncache.http.handlers.NearCacheRouteHandlers;
import com.bhf.aeroncache.http.requests.ClusterToolsRequest;
import com.bhf.aeroncache.models.counters.AeronCountersFanoutResponse;
import com.bhf.aeroncache.models.counters.AeronCountersResponse;
import com.bhf.aeroncache.http.responses.AggregatedPurgeResponse;
import com.bhf.aeroncache.http.responses.CacheDetails;
import com.bhf.aeroncache.http.responses.ClusterToolsResponse;
import com.bhf.aeroncache.models.snapshot.RecordingPurgeResponse;
import com.bhf.aeroncache.http.responses.RequestErrorResponse;
import com.bhf.aeroncache.models.snapshot.SnapshotInfoResponse;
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
import com.bhf.aeroncache.services.cache.CacheClientAgent;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.CacheRequestConsumingPublisher;
import com.bhf.aeroncache.services.cache.QueueInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.QueuedCacheClientAgent;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import com.bhf.aeroncache.services.cache.RingBufferAeronCacheClusterListener;
import com.bhf.aeroncache.services.cache.RingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.GroupedResponseHandler;
import com.bhf.aeroncache.services.cache.impl.CacheResponseMapObservers;
import com.bhf.aeroncache.services.cache.impl.EnqueuingCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import io.aeron.cluster.client.EgressListener;
import com.bhf.aeroncache.services.cache.impl.RBCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.RBCountersRequestPublisher;
import com.bhf.aeroncache.services.cacheclient.CacheClientFactory;
import com.bhf.aeroncache.services.cluster.BlockingClusterRequestPublisher;
import com.bhf.aeroncache.services.cluster.ClusterClientAgent;
import com.bhf.aeroncache.services.cluster.PreEncodedRingBufferInboundCacheRequestSource;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.services.cluster.impl.ObservingClusterRequestPublisher;
import com.bhf.aeroncache.services.cluster.impl.RBClusterMessagePublisher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.ClusterUtils;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.DNSUtils;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import com.bhf.aeroncache.services.cache.subscription.CacheSubscriptionRequestPublisher;
import com.bhf.aeroncache.utils.RingBufferUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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

    /** How long to wait for a triggered snapshot to become durable on the leader before purging. */
    private static final long DURABILITY_TIMEOUT_MS = 60_000L;

    /** Poll interval while awaiting snapshot durability. */
    private static final long DURABILITY_POLL_MS = 1_000L;
    @Setter
    private static int DEFAULT_HTTP_PORT = 7070;
    private static final String DEFAULT_CLUSTER_TOOLS_ENDPOINT = "http://localhost:7080/api/v1/clustertools/";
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
    private static final boolean PRE_ENCODE_CACHE_REQUESTS = false;
    /**
     * Opt in to the queued cache client agent: inbound requests are handed to the agent as command objects and
     * egress responses are drained from a ring buffer, so the agent is the only thread touching the observers.
     * Currently wired for the non-near, non-pre-encode request path; near cache and streaming offer marshalling
     * follow in a later step.
     */
    // TODO(queued-cache-client-agent): default flipped to true so the existing HTTP integration tests exercise
    // the queued path. Revert to "false" before merge; production default must stay off until fully rolled out.
    private static final boolean USE_QUEUED_CLIENT_AGENT =
            Boolean.parseBoolean(System.getenv().getOrDefault("USE_QUEUED_CLIENT_AGENT", "true"));
    private static final int CACHE_CLIENT_QUEUE_CAPACITY = 64 * 1024;
    private static final int MAX_COMMANDS_PER_CYCLE = 256;
    private static final int MAX_RESPONSES_PER_CYCLE = 256;
    private static final long MAX_REQUEST_SIZE_BYTES = 16L * 1024 * 1024;

    private static AeronCacheClusterListener<ReusableString, ReusableString, ReusableString> client;
    /** The egress listener the cluster connection polls into: the decoder directly, or the raw-copy listener feeding the response ring buffer. */
    private static EgressListener egressListener;
    private static CacheClientExecutor cacheClientExecutor;
    private static ResponseRingBufferSource responseRingBufferSource;
    private static ObservingCacheRequestPublisher<ReusableString, ReusableString, ReusableString, String, String, String> cachePublisher;
    private static ObservingCacheRequestPublisher<ReusableString, ReusableString, ReusableLong, String, String, Long> countersPublisher;
    /** The request publisher the route handlers call: the observing publisher directly, or the enqueuing facade in front of it. */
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


    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static List<String> hostArray = new ArrayList<>();
    private static volatile boolean clusteredMode = true;
    public static int BOUND_PORT;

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
            final ManyToOneRingBuffer rb = RingBufferUtils.buildRingbuffer(ClusterUtils.getConfiguredTermLength(16777216* TERM_SIZE_MULTIPLE));
            System.out.println("Starting AeronCache Cluster Interface");

            CacheClientFactory clientFactory = getCacheClientFactory();
            var cacheRequestEncoder = clientFactory.getCacheRequestEncoder();
            var responseDecoder = clientFactory.getCacheResponseDecoder();
            var countersRequestEncoder = clientFactory.getCountersRequestEncoder();
            var countersResponseDecoder = clientFactory.getCountersResponseDecoder();
            var schemaDetailsProvider = clientFactory.getSchemaDetails();
            var indexSupplier = clientFactory.getIndexSupplier();
            var keySupplier = clientFactory.getKeySupplier();
            var valueSupplier = clientFactory.getValueSupplier();

            // Create the near cache stores up front (when enabled) so they can be wired into the
            // subscription publishers below. Priming, stopping and the warm-cache listing are then served
            // by the publisher's near cache coordinator (primeNearCache / stopNearCaching / warmNearCaches),
            // keeping the HTTP gateway's near cache behaviour consistent with the ws/sse/gateway interfaces.
            // Queued cache client agent path (non-pre-encode): inbound requests are handed to the agent as command
            // objects via an executor, and egress responses are copied onto a ring buffer that the agent decodes,
            // so the single agent thread is the only one touching the observers and the near cache. Its near stores
            // (and the subscription services below) therefore drop to non-concurrent structures. The observing
            // publishers and the enqueuing facade the route handlers call need the live cluster connection to
            // publish into, so they are wired after the connection is up (see below).
            final boolean queuedAgent = USE_QUEUED_CLIENT_AGENT && !PRE_ENCODE_CACHE_REQUESTS;

            if (nearCacheEnabled) {
                nearCacheManager = newNearCacheManager(!queuedAgent);
                countersNearCacheManager = newNearCacheManager(!queuedAgent);
            }

            if (queuedAgent) {
                cacheClientExecutor = new CacheClientExecutor(CACHE_CLIENT_QUEUE_CAPACITY);
                final ManyToOneRingBuffer responseRb = RingBufferUtils.buildRingbuffer(
                        ClusterUtils.getConfiguredTermLength(16777216 * TERM_SIZE_MULTIPLE));

                // The connection polls raw egress messages into the ring buffer; the decoder below runs on the
                // agent thread when it drains that ring buffer.
                egressListener = new RingBufferAeronCacheClusterListener(new NoOpClusterSessionEventHandler(),
                        responseRb, HttpIdleStrategies.clusterClientAgentIdleStrategy.get());

                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                responseRingBufferSource = new ResponseRingBufferSource(responseRb, client, MAX_RESPONSES_PER_CYCLE);
            } else {
                if (PRE_ENCODE_CACHE_REQUESTS) {
                    // We encode the SBE messages before dropping them onto an Agrona RB for
                    // sending directly to the cluster
                    CacheRequestPublisher<String, String, String> cacheRequestPublisher = new RBClusterMessagePublisher(cache, rb,
                            HttpIdleStrategies.clusterMessagePublisherIdleStrategy.get(), cacheRequestEncoder);

                    BlockingClusterRequestPublisher blockingRequestPublisher = new ClusterMessagePublisher(cache,
                            HttpIdleStrategies.blockingPublisherIdleStrategy.get(), clientFactory.getCacheRequestEncoder());
                    cachePublisher = new ObservingClusterRequestPublisher(cacheRequestPublisher,
                            blockingRequestPublisher);

                    if (nearCacheEnabled) {
                        subscriptionService = new CacheSubscriptionRequestPublisher(cacheRequestPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID);
                    }
                } else {
                    // Drop normalised cache requests onto an Agrona RB for encoding
                    // to SBE on the Agent thread
                    CacheRequestPublisher<String, String, String> rbPublisher = new RBCacheRequestPublisher(rb);
                    cachePublisher = new ObservingCacheRequestPublisher(rbPublisher);

                    CacheRequestPublisher<String, String, Long> countersRbPublisher = new RBCountersRequestPublisher(rb);
                    countersPublisher = new ObservingCacheRequestPublisher<>(countersRbPublisher);

                    if (nearCacheEnabled) {
                        subscriptionService = new CacheSubscriptionRequestPublisher(rbPublisher, nearCacheManager, NEAR_CACHE_SESSION_ID);
                        countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersRbPublisher, countersNearCacheManager, NEAR_COUNTERS_SESSION_ID);
                    }
                }

                client = new AeronCacheClusterListener(responseDecoder, schemaDetailsProvider, indexSupplier, keySupplier, valueSupplier);
                if (nearCacheEnabled) {
                    // Route cluster cache callbacks through both the request/response correlator and the
                    // near cache subscription service, so subscription update events keep the local near
                    // cache warm alongside the normal observing publisher.
                    // Register the subscription publishers' near-cache gauges (warm cache count etc.) on the
                    // Prometheus registry, so the warm-caches metric is backed by the same warm-set that serves
                    // the warm cache listing - keeping the HTTP gateway consistent with ws/sse/gateway. The HTTP
                    // near cache is request/response, so its near-subscriber gauges simply read zero.
                    subscriptionService.registerMetrics(metrics.registry(), "cache");
                    countersSubscriptionService.registerMetrics(metrics.registry(), "counters");
                    nearCacheHandlers = new NearCacheRouteHandlers(nearCacheManager,
                            subscriptionService.nearCache(), HttpApplication::getCache);
                    countersNearCacheHandlers = new CountersNearCacheRouteHandlers(countersNearCacheManager,
                            countersSubscriptionService.nearCache(), HttpApplication::getCache);
                    client.setCacheResultsCallbacks(new GroupedResponseHandler(List.of(cachePublisher, subscriptionService)));
                    client.setCountersResultsCallbacks(new GroupedResponseHandler(List.of(countersPublisher, countersSubscriptionService)));
                } else {
                    client.setCacheResultsCallbacks(cachePublisher);
                    client.setCountersResultsCallbacks(countersPublisher);
                }
                client.setCountersCacheResponseDecoder(countersResponseDecoder);
                cacheRequestPublisher = cachePublisher;
                countersRequestPublisher = countersPublisher;
                egressListener = client;
            }

            // Non-queued paths wire the reconnect coordinator and the routes up front, before the connection:
            // their subscription publishers drop requests onto a ring buffer and do not need the live cluster.
            // The queued agent instead publishes directly to the cluster on the agent thread, so its
            // subscription services, coordinator and near routes are wired after the connection is up (see the
            // queued agent block below). The coordinator clears the near caches on backend loss and re-primes
            // them on reconnect, holding the gateway not-ready until re-hydration completes.
            if (!queuedAgent) {
                coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), clusterConnected::set,
                        NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);
                setupCacheRouteHandlers(app);
                setupCacheCountersRouteHandlers(app);
                if (nearCacheEnabled) {
                    setupNearCacheManagementRoutes(app);
                    setupNearCountersManagementRoutes(app);
                }
            }

            var podName = System.getenv("POD_ADDRESS");
            var allHosts = System.getenv("CLUSTER_ADDRESSES");

            System.out.println("POD_ADDRESS=" + podName);
            System.out.println("CLUSTER_ADDRESSES=" + allHosts);

            var egressIP = DNSUtils.getThisHostName();
            hostArray = allHosts!=null ? List.of(allHosts.split(",")) : List.of("localhost");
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

            if (useClusteredMode) {
                buildClusterConnection(egressIP, ingressEndpoints, aeronCtx.aeronDirectoryName());
            } else {

                final Aeron aeron = Aeron.connect(aeronCtx);
                buildUnclusteredConnection(aeron);
            }

            System.out.println("Building cluster agent for http service, cluster connected: "+clusterConnected.get());
            var clusterClientAgentIdleStrategy = HttpIdleStrategies.clusterClientAgentIdleStrategy.get();
            var clusterMessagePublisherIdleStrategy = HttpIdleStrategies.clusterMessagePublisherIdleStrategy.get();
            var cacheProtocolPublisher = new ClusterMessagePublisher(cache,
                    clusterMessagePublisherIdleStrategy, cacheRequestEncoder);

            var countersProtocolPublisher = new ClusterMessagePublisher<>(cache, clusterMessagePublisherIdleStrategy, countersRequestEncoder);

            final org.agrona.concurrent.Agent agent;
            if (queuedAgent) {
                // Observing publishers publish directly to the cluster on the agent thread; the route handlers
                // call the enqueuing facade, which hands each request to the agent as a command. Both the
                // observer registration (here, on the agent thread) and its later resolution (when the agent
                // decodes the response) therefore run on the one thread.
                // Non-concurrent observer stores: the queued agent is the only thread that registers and
                // resolves these one-shot observers, so plain HashMaps avoid the ConcurrentHashMap overhead.
                var observingCachePublisher = new ObservingCacheRequestPublisher(cacheProtocolPublisher,
                        new CacheResponseMapObservers<>(false));
                var observingCountersPublisher = new ObservingCacheRequestPublisher<>(countersProtocolPublisher,
                        new CacheResponseMapObservers<>(false));

                if (nearCacheEnabled) {
                    // The near cache subscription services publish directly to the cluster too. Priming,
                    // stopping, reprime and the warm-copy hydration replay all run on the single agent thread:
                    // the management/read routes and the connection-change callback are marshalled through the
                    // executor, and the near-cache update stream is decoded on the agent. The hydration replay
                    // is re-submitted to the agent in bounded chunks (setTaskRunner) so one large replay cannot
                    // monopolise the thread and head-of-line-block decode or dispatch.
                    subscriptionService = new CacheSubscriptionRequestPublisher(cacheProtocolPublisher,
                            nearCacheManager, NEAR_CACHE_SESSION_ID, false);
                    countersSubscriptionService = new CacheSubscriptionRequestPublisher(countersProtocolPublisher,
                            countersNearCacheManager, NEAR_COUNTERS_SESSION_ID, false);
                    subscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
                    countersSubscriptionService.nearCache().setTaskRunner(cacheClientExecutor);
                    subscriptionService.registerMetrics(metrics.registry(), "cache");
                    countersSubscriptionService.registerMetrics(metrics.registry(), "counters");
                    nearCacheHandlers = new NearCacheRouteHandlers(nearCacheManager,
                            subscriptionService.nearCache(), HttpApplication::getCache);
                    countersNearCacheHandlers = new CountersNearCacheRouteHandlers(countersNearCacheManager,
                            countersSubscriptionService.nearCache(), HttpApplication::getCache);
                    client.setCacheResultsCallbacks(new GroupedResponseHandler(List.of(observingCachePublisher, subscriptionService)));
                    client.setCountersResultsCallbacks(new GroupedResponseHandler(List.of(observingCountersPublisher, countersSubscriptionService)));
                } else {
                    client.setCacheResultsCallbacks(observingCachePublisher);
                    client.setCountersResultsCallbacks(observingCountersPublisher);
                }

                cacheRequestPublisher = new EnqueuingCacheRequestPublisher<>(cacheClientExecutor, observingCachePublisher);
                countersRequestPublisher = new EnqueuingCacheRequestPublisher<>(cacheClientExecutor, observingCountersPublisher);

                // Now that the subscription services exist, wire the reconnect coordinator and the routes. The
                // connection-change callback is routed through the executor (onRawConnectionChanged), so the
                // coordinator is only ever driven on the agent thread - even for the initial synchronous
                // connect, whose queued command runs on the agent's first cycle once everything below is wired.
                coordinator = new NearCacheReconnectCoordinator(nearCacheReprimers(), clusterConnected::set,
                        NearCacheReconnectCoordinator.DEFAULT_REHYDRATE_TIMEOUT_MILLIS);
                setupCacheRouteHandlers(app);
                setupCacheCountersRouteHandlers(app);
                if (nearCacheEnabled) {
                    setupNearCacheManagementRoutes(app);
                    setupNearCountersManagementRoutes(app);
                }

                log.info("Using queued cache client agent: single-threaded observers{} over an inbound command queue and a response ring buffer",
                        nearCacheEnabled ? " and near cache" : "");
                agent = new QueuedCacheClientAgent(cache,
                        new QueueInboundCacheRequestSource(cacheClientExecutor, MAX_COMMANDS_PER_CYCLE),
                        responseRingBufferSource, clusterClientAgentIdleStrategy,
                        "AeronCache-QueuedCacheClient-Agent", true, true);
            } else {
                agent = PRE_ENCODE_CACHE_REQUESTS ?
                        new ClusterClientAgent(cache, new PreEncodedRingBufferInboundCacheRequestSource(rb, cache),
                                clusterClientAgentIdleStrategy, "AeronCache-ClusterClient-Agent", true, true) :
                        new CacheClientAgent(cache, new RingBufferInboundCacheRequestSource(rb, cacheProtocolPublisher, countersProtocolPublisher),
                                clusterClientAgentIdleStrategy, "AeronCache-CacheClient-Agent", true, true);
            }

            var errorHandler = new RethrowingErrorHandler();
            var errorCounter = (org.agrona.concurrent.status.AtomicCounter) null;
            final IdleStrategy agentRunnerIdleStrategy = HttpIdleStrategies.agentRunnerIdleStrategy.get();
            agentRunner = new AgentRunner(agentRunnerIdleStrategy, errorHandler, errorCounter, agent);
            AgentRunner.startOnThread(agentRunner);
        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }

        var httpPort = app.port();
        log.info("Started HTTP interface on port "+httpPort);
        return httpPort;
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
        if (cacheClientExecutor != null) {
            // Queued agent: the near cache must only be cleared/re-primed on the single agent thread, but this
            // callback can fire on the bootstrap thread (initial connect), the agent thread (reconnect during
            // pollEgress/keepAlive) or an Aeron conductor thread (error-driven disconnect). Marshal it onto the
            // agent so near state stays single-threaded. The initial connect's command simply queues and runs
            // on the agent's first cycle, by which point the coordinator and cache are wired.
            cacheClientExecutor.submit(() -> coordinator.onConnectionChanged(cache, connected));
            return;
        }
        coordinator.onConnectionChanged(cache, connected);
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
                .post("/api/v1/shutdown", HttpApplication::handleShutdownCluster)
                .post("/api/v1/snapshot", HttpApplication::handleTakeSnapshot)
                .post("/api/v1/snapshot-and-purge", HttpApplication::handleSnapshotAndPurge)
                .get("/api/v1/snapshot-info", HttpApplication::handleGetSnapshotInfo)
                .get("/api/v1/aeron-counters", HttpApplication::handleGetAeronCounters)
                .get(LIVENESS, HttpApplication::handleGetLiveness)
                .get(READINESS, HttpApplication::handleGetReadiness)
                .get("/prometheus", ctx -> ctx.contentType(PROMO_MICROMETER_CONTENT_TYPE).result(registry.scrape()))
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
     * Wrap a near cache route handler so it runs on the single cache client agent thread when the queued agent
     * is active. Every near cache touch (reads, priming, stopping) then happens on the one thread that also
     * writes the near cache from egress, so the near cache and its coordinator need no cross-thread
     * synchronisation. The Javalin worker hands the work to the agent and blocks until it completes, so the
     * response is produced on the agent thread and sent by Javalin once control returns. The handlers only
     * fire-and-forget cluster subscribes (priming), never awaiting a cluster response, so this cannot deadlock
     * the agent against its own egress poll. Without the queued agent (executor null) the handler runs inline.
     *
     * @param delegate the near cache handler to marshal onto the agent thread.
     * @return the wrapped handler.
     */
    private static Handler onNearCacheAgentThread(Handler delegate) {
        return ctx -> {
            if (cacheClientExecutor == null) {
                delegate.handle(ctx);
                return;
            }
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

    private static void handleShutdownCluster(@NotNull Context context) {
        log.info("Got shutdown cluster request");
        makeClusterToolsRequest(context, "shutdown");
    }

    private static void handleTakeSnapshot(@NotNull Context context) {
        log.info("Got take snapshot request");
        makeClusterToolsRequest(context, "snapshot");
    }

    private static void handleSnapshotAndPurge(@NotNull Context context) {
        log.info("Got snapshot-and-purge request");
        fanOutSnapshotAndPurge(context);
    }

    /**
     * Fan a snapshot-and-purge across every cluster node and aggregate the results for the UI.
     *
     * <p>The snapshot is taken on the first node only: {@code ClusterTool snapshot} signals a
     * cluster-wide, leader-coordinated snapshot, so one node is authoritative and every node ends up
     * snapshotting. Issuing {@code snapshot-and-purge} to every node would instead trigger one
     * cluster-wide snapshot per node. The purge, by contrast, is local to each node's own archive, so
     * it must be sent to every node to reclaim disk cluster-wide - the first node is purged by its
     * {@code snapshot-and-purge} and the rest by a plain {@code purge}.
     *
     * <p>If the snapshot on the first node does not complete and become durable, no node is purged and
     * the overall result is a failure. Each remaining node's purge is independent: one failing node
     * does not stop the others, but it does make the aggregate result unsuccessful. The per-node
     * {@link RecordingPurgeResponse}s are summed into a single {@link AggregatedPurgeResponse}.
     *
     * @param context the Javalin context.
     */
    private static void fanOutSnapshotAndPurge(Context context) {
        if (hostArray.isEmpty()) {
            context.status(HTTPStatusUtils.BAD_REQUEST);
            context.json(new RequestErrorResponse("Error making snapshot-and-purge request",
                    "no cluster tools hosts configured", CacheOperationStatus.ERROR));
            return;
        }

        var clusterToolsFolder = System.getenv().getOrDefault("CLUSTER_FOLDER", "node0/cluster");

        // 1. Take the cluster-wide snapshot on the leader. `ClusterTool snapshot` only succeeds on the
        //    leader (exit code 0); a follower returns a non-zero exit code. Iterating the nodes finds the
        //    leader and triggers the single, cluster-wide snapshot - every node then snapshots.
        String leaderHost = null;
        long snapshotsBefore = -1L;
        for (String host : hostArray) {
            final long before = readSnapshotCount(host);
            final ClusterToolsResponse resp = callSnapshotTool(host, clusterToolsFolder);
            if (resp != null && resp.exitCode() == 0) {
                leaderHost = host;
                snapshotsBefore = before;
                break;
            }
        }
        if (leaderHost == null) {
            context.status(HTTPStatusUtils.INTERNAL_SERVER_ERROR);
            context.json(new AggregatedPurgeResponse(false, 0L,
                    "no leader node accepted the snapshot (is the cluster active?)", List.of()));
            return;
        }

        // 2. Wait for the new snapshot to become durable on the leader before purging, so a purge never
        //    runs against a cluster that has not yet persisted the snapshot just taken.
        if (!awaitLeaderSnapshotDurable(leaderHost, snapshotsBefore)) {
            context.status(HTTPStatusUtils.INTERNAL_SERVER_ERROR);
            context.json(new AggregatedPurgeResponse(false, 0L,
                    "snapshot triggered on " + leaderHost + " did not become durable within "
                            + DURABILITY_TIMEOUT_MS + "ms; skipped purging", List.of()));
            return;
        }

        // 3. Purge every node locally; the snapshot is durable cluster-wide, so each node trims its own
        //    archive up to its retention floor.
        var nodeResults = new ArrayList<AggregatedPurgeResponse.NodePurgeResult>();
        for (String host : hostArray) {
            nodeResults.add(callPurgeTool(host, "purge", clusterToolsFolder));
        }

        boolean allSucceeded = nodeResults.stream().allMatch(AggregatedPurgeResponse.NodePurgeResult::success);
        var response = aggregate(nodeResults, allSucceeded, null);
        context.status(allSucceeded ? HTTPStatusUtils.OK : HTTPStatusUtils.INTERNAL_SERVER_ERROR);
        context.json(response);
    }

    /**
     * POST a purge-style cluster tools command ({@code snapshot-and-purge} or {@code purge}) to one
     * node's clustertools sidecar and map its {@link RecordingPurgeResponse} to a per-node result. Any
     * transport error or non-2xx/unsuccessful response is captured as a failed node result rather than
     * aborting the fan-out.
     *
     * @param host               the sidecar host to contact.
     * @param command            the cluster tools command.
     * @param clusterToolsFolder the cluster folder to pass in the request.
     * @return the per-node purge result.
     */
    private static AggregatedPurgeResponse.NodePurgeResult callPurgeTool(String host, String command,
                                                                         String clusterToolsFolder) {
        String hostUri = "http://" + host + ":" + CLUSTER_TOOLS_PORT + "/api/v1/clustertools/";
        try {
            var jsonBody = OBJECT_MAPPER.writeValueAsString(new ClusterToolsRequest(command, clusterToolsFolder));
            log.info("Sending {} request to host: {}", command, hostUri);

            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            var purge = OBJECT_MAPPER.readValue(httpResponse.body(), RecordingPurgeResponse.class);
            boolean ok = httpResponse.statusCode() / 100 == 2 && purge.success();
            if (!ok) {
                log.error("{} request for host {} returned status {} (success={})",
                        command, host, httpResponse.statusCode(), purge.success());
            }
            return new AggregatedPurgeResponse.NodePurgeResult(host, ok, purge.reclaimedBytes(), purge.message());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.error("{} request failed for host {}", command, host, e);
            return new AggregatedPurgeResponse.NodePurgeResult(host, false, 0L, "request failed: " + e.getMessage());
        }
    }

    /**
     * Combine the per-node purge results into a single aggregated response.
     *
     * @param nodeResults     the per-node results, in contact order.
     * @param success         the overall success flag.
     * @param overrideMessage a specific summary message, or {@code null} to derive one.
     * @return the aggregated response.
     */
    private static AggregatedPurgeResponse aggregate(List<AggregatedPurgeResponse.NodePurgeResult> nodeResults,
                                                     boolean success, String overrideMessage) {
        long totalReclaimed = nodeResults.stream()
                .mapToLong(AggregatedPurgeResponse.NodePurgeResult::reclaimedBytes)
                .sum();
        String message = overrideMessage != null
                ? overrideMessage
                : success
                    ? "Snapshot taken and " + nodeResults.size() + " node(s) purged; reclaimed " + totalReclaimed + " bytes"
                    : "Snapshot-and-purge completed with errors on one or more nodes; reclaimed " + totalReclaimed + " bytes";
        return new AggregatedPurgeResponse(success, totalReclaimed, message, List.copyOf(nodeResults));
    }

    /**
     * POST a {@code snapshot} command to one node's clustertools sidecar. {@code ClusterTool snapshot}
     * succeeds (exit code 0) only on the leader and triggers a cluster-wide snapshot; a follower
     * returns a non-zero exit code and takes no snapshot.
     *
     * @param host               the sidecar host to contact.
     * @param clusterToolsFolder the cluster folder to pass in the request.
     * @return the sidecar's response, or {@code null} on a transport/parse error or non-2xx status.
     */
    private static ClusterToolsResponse callSnapshotTool(String host, String clusterToolsFolder) {
        String hostUri = "http://" + host + ":" + CLUSTER_TOOLS_PORT + "/api/v1/clustertools/";
        try {
            var jsonBody = OBJECT_MAPPER.writeValueAsString(new ClusterToolsRequest("snapshot", clusterToolsFolder));
            log.info("Sending snapshot request to host: {}", hostUri);
            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
            HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (httpResponse.statusCode() / 100 != 2) {
                log.warn("snapshot request to {} returned status {}", host, httpResponse.statusCode());
                return null;
            }
            return OBJECT_MAPPER.readValue(httpResponse.body(), ClusterToolsResponse.class);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.warn("snapshot request to {} failed: {}", host, e.getMessage());
            return null;
        }
    }

    /**
     * Read the current retained snapshot count from one node's clustertools sidecar.
     *
     * @param host the sidecar host to query.
     * @return the snapshot count, or -1 on a transport/parse error or non-2xx status.
     */
    private static long readSnapshotCount(String host) {
        String hostUri = "http://" + host + ":" + CLUSTER_TOOLS_PORT + "/api/v1/clustertools/snapshot-info";
        try {
            var httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(hostUri))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (httpResponse.statusCode() / 100 != 2) {
                return -1L;
            }
            return OBJECT_MAPPER.readValue(httpResponse.body(), SnapshotInfoResponse.class).snapshotCount();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } catch (Exception e) {
            log.warn("snapshot-info request to {} failed: {}", host, e.getMessage());
            return -1L;
        }
    }

    /**
     * Poll the leader's snapshot count until it rises above the pre-snapshot baseline, signalling the
     * snapshot just triggered has become durable.
     *
     * @param leaderHost      the leader's sidecar host.
     * @param snapshotsBefore the snapshot count observed before triggering the snapshot.
     * @return true once the count advances within the timeout, false otherwise.
     */
    private static boolean awaitLeaderSnapshotDurable(String leaderHost, long snapshotsBefore) {
        final long deadline = System.currentTimeMillis() + DURABILITY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (readSnapshotCount(leaderHost) > snapshotsBefore) {
                return true;
            }
            try {
                Thread.sleep(DURABILITY_POLL_MS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * Relay the latest snapshot info from a clustertools sidecar to the UI. Queries each cluster host's
     * sidecar and returns the first that reports a present snapshot (all nodes snapshot together, so any
     * is authoritative); otherwise returns the first 200 response, or an empty "no snapshot" result.
     *
     * @param context the Javalin context.
     */
    private static void handleGetSnapshotInfo(@NotNull Context context) {
        SnapshotInfoResponse firstResponse = null;

        for (String host : hostArray) {
            try {
                String hostUri = "http://" + host + ":" + CLUSTER_TOOLS_PORT + "/api/v1/clustertools/snapshot-info";
                var httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(hostUri))
                        .header("Accept", "application/json")
                        .GET()
                        .build();

                HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());

                if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                    var response = OBJECT_MAPPER.readValue(httpResponse.body(), SnapshotInfoResponse.class);
                    if (response.snapshotPresent()) {
                        context.status(HTTPStatusUtils.OK);
                        context.json(response);
                        return;
                    }
                    if (firstResponse == null) {
                        firstResponse = response;
                    }
                } else {
                    log.error("snapshot-info request failed for host {} with status code: {}", host, httpResponse.statusCode());
                }
            } catch (IOException e) {
                log.error("snapshot-info request failed for host {}", host);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }

        context.status(HTTPStatusUtils.OK);
        context.json(firstResponse != null
                ? firstResponse
                : new SnapshotInfoResponse(false, -1, -1, -1, -1, 0, 0, null));
    }

    /**
     * Gather the Aeron media driver counters from every node's clustertools sidecar for the UI's
     * observability dashboard. A node that cannot be reached is reported as unreachable rather than
     * failing the whole request.
     *
     * @param context the Javalin context.
     */
    private static void handleGetAeronCounters(@NotNull Context context) {
        final List<AeronCountersFanoutResponse.NodeCounters> nodes = new ArrayList<>();

        for (String host : hostArray) {
            AeronCountersResponse counters = null;
            try {
                String hostUri = "http://" + host + ":" + CLUSTER_TOOLS_PORT + "/api/v1/clustertools/counters";
                var httpRequest = HttpRequest.newBuilder()
                        .uri(URI.create(hostUri))
                        .header("Accept", "application/json")
                        .timeout(java.time.Duration.ofSeconds(3))
                        .GET()
                        .build();
                HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());
                if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                    counters = OBJECT_MAPPER.readValue(httpResponse.body(), AeronCountersResponse.class);
                } else {
                    log.warn("counters request to {} failed with status code: {}", host, httpResponse.statusCode());
                }
            } catch (IOException e) {
                log.warn("counters request to {} failed: {}", host, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
            nodes.add(new AeronCountersFanoutResponse.NodeCounters(host, counters != null, counters));
        }

        context.status(HTTPStatusUtils.OK);
        context.json(new AeronCountersFanoutResponse(clusteredMode ? "CLUSTERED" : "EPHEMERAL", hostArray.size(), nodes));
    }

    private static void makeClusterToolsRequest(Context context, String command) {
        var clusterToolsFolder = System.getenv().getOrDefault("CLUSTER_FOLDER", "node0/cluster");
        var requestBody = new ClusterToolsRequest(command, clusterToolsFolder);

        try {
            var jsonBody = OBJECT_MAPPER.writeValueAsString(requestBody);

            for (String host : hostArray) {
                try {
                    String hostUri = "http://" + host + ":"+CLUSTER_TOOLS_PORT+"/api/v1/clustertools/";
                    log.info("Sending {} request to host: {}", command, hostUri);

                    var httpRequest = HttpRequest.newBuilder()
                            .uri(URI.create(hostUri))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                            .build();

                    HttpResponse<String> httpResponse = HTTP_CLIENT.send(httpRequest, HttpResponse.BodyHandlers.ofString());

                    if (httpResponse.statusCode() == HTTPStatusUtils.OK) {
                        var response = OBJECT_MAPPER.readValue(httpResponse.body(), ClusterToolsResponse.class);

                        if(response.exitCode()==0) {
                            context.status(HTTPStatusUtils.OK);
                            context.json(response);
                            break;
                        }
                    } else {
                        log.error("Cluster tools request failed for host {} with status code: {}", host, httpResponse.statusCode());
                    }
                } catch (IOException e) {
                    log.error("Cluster tools request failed for host {}", host);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }

            context.status(HTTPStatusUtils.OK);
            ClusterToolsResponse response = new ClusterToolsResponse(command, clusterToolsFolder, -1);
            context.json(response);
        } catch (Exception e) {
            log.error("Error making cluster tools request", e);
            context.status(HTTPStatusUtils.BAD_REQUEST);
            var errorResponse = new RequestErrorResponse("Error making cluster tools request for " + command, e.getMessage(),
                    CacheOperationStatus.ERROR);
            context.json(errorResponse);
        }
    }

    private static void checkClusterConnectivity(Context ctx) {
        // Liveness must reflect process health, not backend connectivity, so it is never gated here: a
        // backend outage must not turn the liveness probe into a kubelet-driven pod restart. Readiness and
        // the cache API routes stay gated, so traffic is still steered away while disconnected.
        if (LIVENESS.equals(ctx.path())) {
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


}
