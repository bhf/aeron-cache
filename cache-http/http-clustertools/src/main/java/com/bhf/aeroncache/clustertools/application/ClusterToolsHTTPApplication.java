package com.bhf.aeroncache.clustertools.application;

import com.bhf.aeroncache.clustertools.archive.RecordingPurger;
import com.bhf.aeroncache.clustertools.config.ClusterToolsConfig;
import com.bhf.aeroncache.clustertools.counters.AeronCountersPrometheusFormatter;
import com.bhf.aeroncache.clustertools.counters.AeronCountersReader;
import com.bhf.aeroncache.clustertools.process.ClusterToolProcessRunner;
import com.bhf.aeroncache.clustertools.schedule.SnapshotScheduler;
import com.bhf.aeroncache.services.cache.snapshot.SnapshotPurgeCheckFactory;
import com.bhf.aeroncache.services.cache.snapshot.SnapshotPurgeCheck;
import com.bhf.aeroncache.clustertools.snapshot.SnapshotInfoReader;
import com.bhf.aeroncache.http.requests.ClusterToolsRequest;
import com.bhf.aeroncache.http.responses.ClusterToolsResponse;
import com.bhf.aeroncache.models.snapshot.RecordingPurgeResponse;
import com.bhf.aeroncache.models.snapshot.SnapshotInfoResponse;
import com.bhf.aeroncache.utils.CorsUtils;
import com.bhf.aeroncache.utils.HTTPStatusUtils;
import io.jooby.Context;
import io.jooby.Jooby;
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

import java.io.File;
import java.util.ServiceLoader;

/**
 * HTTP sidecar exposing cluster-tool actions (snapshot / purge / shutdown), snapshot info and the
 * co-located Aeron media driver's counters, on Jooby + Netty.
 *
 * <p>Replaces the Javalin implementation with the same static launch surface ({@link #setPORT(int)},
 * {@link #main(String[])}, {@link #BOUND_PORT}), routes, status codes and JSON shapes - the monolith and
 * the integration harness drive it unchanged. The {@link SnapshotScheduler} and the cluster-tool readers
 * are untouched; only the web-framework glue differs.
 *
 * <p>Routes are registered in the Jooby instance initializer (Jooby registers all routes before the
 * server starts); the collaborators they call are the class-loaded statics. Routes are registered without
 * a trailing slash because Jooby will not match a request against a route pattern ending in "/" even with
 * {@code ignoreTrailingSlash} set, whereas a slash-less route matches both forms - and both the HTTP
 * gateway client and the integration harness POST to {@code /api/v1/clustertools/} and probe
 * {@code /readiness/} with a trailing slash.
 */
@Log4j2
public class ClusterToolsHTTPApplication extends Jooby {

    public static final String PROMO_MICROMETER_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    @Setter
    private static int PORT = 7080;
    // Registered slash-less (see class javadoc); matches both "/api/v1/clustertools" and the trailing-slash
    // form the callers use.
    private static final String CLUSTER_TOOLS_API = "/api/v1/clustertools";
    private static final String SNAPSHOT_INFO = CLUSTER_TOOLS_API + "/snapshot-info";
    private static final String COUNTERS = CLUSTER_TOOLS_API + "/counters";
    private static final String LIVENESS = "/liveness";
    private static final String READINESS = "/readiness";
    public static int BOUND_PORT;

    private static final ClusterToolsConfig CONFIG = ClusterToolsConfig.fromEnvironment();
    private static final SnapshotInfoReader SNAPSHOT_INFO_READER = new SnapshotInfoReader();
    private static final ClusterToolProcessRunner TOOL_RUNNER = new ClusterToolProcessRunner();
    private static final RecordingPurger RECORDING_PURGER = new RecordingPurger(CONFIG);
    private static final AeronCountersReader COUNTERS_READER = new AeronCountersReader(CONFIG);

    /** The Micrometer registry backing {@code /prometheus}, built before the server bootstraps. */
    private static PrometheusMeterRegistry registry;

    /**
     * Result of the most recent purge run (scheduled or on-demand), surfaced via snapshot-info.
     */
    private static volatile RecordingPurgeResponse lastPurgeResult;

    /**
     * The strategy gating the scheduled snapshot + purge, selected by {@code SNAPSHOT_CHECK_STRATEGY}.
     */
    private static final SnapshotPurgeCheck SNAPSHOT_PURGE_CHECK = createSnapshotPurgeCheck();

    /**
     * Build the configured scheduled snapshot + purge check from the {@link SnapshotPurgeCheckFactory}
     * SPI implementation on the runtime classpath (the cache implementation module), wiring it with this
     * sidecar's readers. The concrete checks are not referenced at compile time - only the SPI is.
     *
     * @return the configured check.
     */
    private static SnapshotPurgeCheck createSnapshotPurgeCheck() {
        final SnapshotPurgeCheckFactory factory = ServiceLoader.load(SnapshotPurgeCheckFactory.class)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "No SnapshotPurgeCheckFactory found on the classpath; is a cache implementation "
                                + "module (e.g. map-cache-core) a runtime dependency?"));
        return factory.create(
                CONFIG.getSnapshotCheckStrategy(),
                CONFIG.getSnapshotCheckPollInterval(),
                CONFIG.getSnapshotInterval(),
                CONFIG.getSnapshotCheckStateChangeThreshold(),
                CONFIG.getSnapshotCheckArchiveGrowthBytes(),
                COUNTERS_READER::read,
                () -> SNAPSHOT_INFO_READER.read(clusterDir(), CONFIG.getArchiveDir(), lastPurgeResult),
                () -> lastPurgeResult);
    }

    private static final SnapshotScheduler SNAPSHOT_SCHEDULER = new SnapshotScheduler(
            CONFIG, TOOL_RUNNER, SNAPSHOT_INFO_READER, RECORDING_PURGER,
            result -> lastPurgeResult = result, SNAPSHOT_PURGE_CHECK);

    /**
     * Register every route. Jooby registers all routes before the server starts; the handlers are the
     * class-loaded statics and {@link #registry} is built by {@link #startHTTPServer()} before the
     * instance is constructed.
     */
    {
        setRouterOptions(new RouterOptions().setIgnoreTrailingSlash(true));
        install(new JacksonModule());
        installCors();

        post(CLUSTER_TOOLS_API, ClusterToolsHTTPApplication::handleClusterToolsRequest);
        get(SNAPSHOT_INFO, ClusterToolsHTTPApplication::handleGetSnapshotInfo);
        get(COUNTERS, ClusterToolsHTTPApplication::handleGetCounters);
        get(LIVENESS, ClusterToolsHTTPApplication::handleGetLiveness);
        get(READINESS, ClusterToolsHTTPApplication::handleGetReadiness);
        get("/prometheus", ClusterToolsHTTPApplication::handleGetPrometheus);
    }

    public static void main(String[] args) {
        startHTTPServer();
        SNAPSHOT_SCHEDULER.start();
    }

    /**
     * Build the Micrometer registry and start the Jooby HTTP server on Netty, leaving the bound port in
     * {@link #BOUND_PORT}.
     *
     * @return the bound port.
     */
    private static int startHTTPServer() {
        initMetrics();
        var serverOptions = new ServerOptions().setPort(PORT);
        var nettyServer = new NettyServer(serverOptions);
        runApp(new String[]{}, nettyServer, ClusterToolsHTTPApplication::new);
        BOUND_PORT = serverOptions.getPort();
        log.info("Started HTTP ClusterTools interface on port {}", BOUND_PORT);
        return BOUND_PORT;
    }

    /**
     * Build the Micrometer registry that backs {@code /prometheus}, binding the JVM/process meters and
     * the common application tag. Replaces Javalin's Micrometer plugin with the manual wiring Jooby needs,
     * mirroring {@code http-server-jooby}.
     */
    private static void initMetrics() {
        registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().commonTags("application", "aeron-cache-http-cluster-tools");
        new ClassLoaderMetrics().bindTo(registry);
        new JvmMemoryMetrics().bindTo(registry);
        new JvmGcMetrics().bindTo(registry);
        new JvmThreadMetrics().bindTo(registry);
        new UptimeMetrics().bindTo(registry);
        new ProcessorMetrics().bindTo(registry);
        new DiskSpaceMetrics(new File(System.getProperty("user.dir"))).bindTo(registry);
    }

    /**
     * Install the CORS filter. Jooby's {@link CorsHandler} reads the Origin header via a throwing accessor,
     * allocating a stack trace on every request without one; gate it on a cheap non-throwing presence check
     * so only genuine cross-origin requests (and OPTIONS preflights) enter the handler, mirroring
     * {@code http-server-jooby}.
     */
    private void installCors() {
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
    }

    /**
     * Dispatch a cluster-tools request to the requested tool.
     *
     * @param ctx The context.
     * @return the response to render.
     */
    private static Object handleClusterToolsRequest(Context ctx) {
        var request = ctx.body(ClusterToolsRequest.class);
        log.info("Got cluster tools request: {}", request);

        return switch (request.tool()) {
            case "snapshot" -> runClusterTool(request, ctx, "snapshot");
            case "shutdown" -> handleShutdown(request, ctx);
            case "purge" -> handlePurge(ctx);
            case "snapshot-and-purge" -> handleSnapshotAndPurge(ctx);
            default -> {
                ctx.setResponseCode(400);
                yield "Unknown tool: " + request.tool();
            }
        };
    }

    /**
     * Run the cluster {@code shutdown} tool, unless it has been disabled via
     * {@code SHUTDOWN_ENDPOINT_ENABLED=false}. When disabled the request is rejected with a 403 so the
     * destructive cluster shutdown cannot be triggered over HTTP.
     *
     * @param request The request to run the shutdown tool.
     * @param ctx     The context.
     * @return the cluster-tools response, or a 403 error when the endpoint is disabled.
     */
    private static Object handleShutdown(ClusterToolsRequest request, Context ctx) {
        if (!CONFIG.isShutdownEndpointEnabled()) {
            log.warn("Rejected shutdown request: shutdown endpoint is disabled (SHUTDOWN_ENDPOINT_ENABLED=false)");
            ctx.setResponseCode(HTTPStatusUtils.FORBIDDEN);
            return "Shutdown endpoint is disabled";
        }
        return runClusterTool(request, ctx, "shutdown");
    }

    /**
     * Purge old cluster log recording segments, reclaiming disk, without taking a new snapshot.
     *
     * @param ctx The context.
     * @return the purge response.
     */
    private static Object handlePurge(Context ctx) {
        var response = RECORDING_PURGER.purge();
        lastPurgeResult = response;
        ctx.setResponseCode(response.success() ? 200 : 500);
        return response;
    }

    /**
     * Take a snapshot, wait for it to become durable, then purge old log segments.
     *
     * @param ctx The context.
     * @return the aggregated purge response.
     */
    private static Object handleSnapshotAndPurge(Context ctx) {
        var response = SNAPSHOT_SCHEDULER.snapshotAndPurge();
        ctx.setResponseCode(response.success() ? 200 : 500);
        return response;
    }

    /**
     * Serve information about the latest cluster snapshot and archive disk usage for the UI.
     *
     * @param ctx The context.
     * @return the snapshot info response.
     */
    private static Object handleGetSnapshotInfo(Context ctx) {
        SnapshotInfoResponse response = SNAPSHOT_INFO_READER.read(clusterDir(), CONFIG.getArchiveDir(), lastPurgeResult);
        ctx.setResponseCode(200);
        return response;
    }

    /**
     * The configured cluster data directory as a {@link File}, or null when {@code CLUSTER_FOLDER} is
     * unset.
     *
     * @return the cluster directory, or null.
     */
    private static File clusterDir() {
        final String clusterFolder = CONFIG.getClusterFolder();
        return clusterFolder == null ? null : new File(clusterFolder);
    }

    /**
     * Scrape the co-located Aeron media driver's counters and return them as JSON.
     *
     * @param ctx The context.
     * @return the counters response, or an error string.
     */
    private static Object handleGetCounters(Context ctx) {
        final String dirOverride = ctx.query("dir").valueOrNull();
        final String aeronDirectoryName = (dirOverride != null && !dirOverride.isBlank())
                ? dirOverride.trim()
                : COUNTERS_READER.aeronDirectoryName();
        try {
            ctx.setResponseCode(200);
            return AeronCountersReader.read(aeronDirectoryName);
        } catch (Exception e) {
            log.error("Failed to scrape Aeron media driver counters from {}", aeronDirectoryName, e);
            ctx.setResponseCode(503);
            return "Could not read Aeron media driver counters from " + aeronDirectoryName + ": " + e.getMessage();
        }
    }

    /**
     * Serve metrics in Prometheus text exposition format.
     *
     * @param ctx The context.
     * @return the metrics body.
     */
    private static Object handleGetPrometheus(Context ctx) {
        final StringBuilder body = new StringBuilder(registry.scrape());
        final String aeronDirectoryName = COUNTERS_READER.aeronDirectoryName();
        try {
            body.append(AeronCountersPrometheusFormatter.format(
                    AeronCountersReader.read(aeronDirectoryName)));
        } catch (Exception e) {
            log.warn("Omitting Aeron media driver counters from /prometheus, could not read {}: {}",
                    aeronDirectoryName, e.getMessage());
        }
        ctx.setResponseType(PROMO_MICROMETER_CONTENT_TYPE);
        return body.toString();
    }

    /**
     * Run the ClusterTool as a seperate process.
     *
     * @param request The request to run ClusterTools.
     * @param ctx     The context.
     * @param command The tool command to run.
     * @return the cluster-tools response, or an error string.
     */
    private static Object runClusterTool(ClusterToolsRequest request, Context ctx, String command) {
        try {
            String requestFolder = request.clusterFolder();

            String cacheDataDir = System.getenv("CLUSTER_FOLDER");
            if (cacheDataDir != null && !cacheDataDir.isBlank()) {
                log.info("Using cache data dir: {}", cacheDataDir);
                requestFolder = cacheDataDir;
            }

            int exitCode = TOOL_RUNNER.run(requestFolder, command);

            ctx.setResponseCode(200);
            return new ClusterToolsResponse(request.tool(), requestFolder, exitCode);
        } catch (Exception e) {
            log.error("Failed to execute Aeron Cache cluster tool command: {}", command, e);
            ctx.setResponseCode(500);
            return "Internal Server Error: " + e.getMessage();
        }
    }

    /**
     * Is the application ready to process requests.
     *
     * @param ctx The context.
     * @return the readiness body.
     */
    private static Object handleGetReadiness(Context ctx) {
        ctx.setResponseCode(HTTPStatusUtils.SERVICE_READY);
        return "Ready";
    }

    /**
     * Is the application live and running.
     *
     * @param ctx The context.
     * @return the liveness body.
     */
    private static Object handleGetLiveness(Context ctx) {
        ctx.setResponseCode(HTTPStatusUtils.SERVICE_LIVE);
        return "Connected";
    }
}
