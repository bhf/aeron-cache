package com.bhf.aeroncache.fanout.application;

import com.bhf.aeroncache.fanout.client.GatewayFanoutClient;
import com.bhf.aeroncache.fanout.config.FanoutConfig;
import com.bhf.aeroncache.fanout.handlers.FanoutRouteHandlers;
import com.bhf.aeroncache.fanout.metrics.FanoutMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import lombok.extern.log4j.Log4j2;

/**
 * HTTP fan-out aggregator for a multi-cache deployment, on Jooby + Netty.
 *
 * <p>Fronts several {@code http-server-jooby} gateways - each in front of its own, disjoint cache
 * cluster - and exposes the same admin/observability endpoints those gateways serve. Each request is
 * scattered to every downstream gateway over HTTP and the responses are gathered back into a single
 * result with the same JSON shape, so existing clients (the UI, scripts) can point at the aggregator
 * unchanged to see a cluster-wide view: all caches, summed stats, every node's Aeron counters, and
 * cluster-wide snapshot / purge / shutdown actions.
 *
 * <p>Unlike the HTTP gateway this is a pure HTTP aggregator: it holds no Aeron cluster connection and
 * no near cache - it only makes outbound HTTP calls to the configured gateways.
 *
 * <p>Routes are registered in the Jooby instance initializer (Jooby registers all routes before the
 * server starts). The route handlers and metrics they call are built in {@link #start(FanoutConfig)}
 * before the server bootstraps, so the statics the route lambdas dereference are already wired by the
 * time the first request arrives. The static launch surface ({@link #start(FanoutConfig)},
 * {@link #main(String[])}, {@link #BOUND_PORT}) is unchanged from the Javalin implementation.
 */
@Log4j2
public class FanoutHttpApplication extends Jooby {

    public static final String PROMETHEUS_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final int MAX_REQUEST_SIZE_BYTES = 16 * 1024 * 1024;

    private static FanoutConfig config;
    private static FanoutRouteHandlers handlers;
    private static FanoutMetrics metrics;
    private static PrometheusMeterRegistry registry;
    public static int BOUND_PORT;

    /**
     * Register every route. Jooby registers all routes before the server starts, so the handlers are
     * referenced through lambdas evaluated per request - they are wired by {@link #start(FanoutConfig)}
     * before the server bootstraps. The aggregator holds no backend connection, so (unlike the HTTP
     * gateway) there is no connectivity gate: liveness and readiness are up as soon as the HTTP interface is.
     */
    {
        // Match Javalin's trailing-slash-insensitive routing: the container health checks probe
        // "/liveness/"/"/readiness/" and clients hit the API with and without a trailing slash. Routes are
        // registered without a trailing slash because Jooby will not match a request against a route pattern
        // that ends in "/" even with ignoreTrailingSlash set, whereas a slash-less route matches both forms.
        setRouterOptions(new RouterOptions().setIgnoreTrailingSlash(true));
        install(new JacksonModule());
        installCors();

        get("/prometheus", ctx -> {
            ctx.setResponseType(PROMETHEUS_CONTENT_TYPE);
            return registry.scrape();
        });
        get("/liveness", FanoutHttpApplication::handleLiveness);
        get("/readiness", FanoutHttpApplication::handleReadiness);

        get("/gatewayInfo", counted("getGatewayInfo", ctx -> handlers.handleGetGatewayInfo()));
        get("/api/v1/caches", counted("getCaches", ctx -> handlers.handleGetCaches()));
        get("/api/v1/counters-caches", counted("getCounterCaches", ctx -> handlers.handleGetCounterCaches()));
        get("/api/v1/stats", counted("getStats", ctx -> handlers.handleGetStats()));
        get("/api/v1/counters-stats", counted("getCounterStats", ctx -> handlers.handleGetCounterStats()));
        get("/api/v1/timers", counted("getTimers", ctx -> handlers.handleGetTimers()));
        get("/api/v1/snapshot-info", counted("getSnapshotInfo", ctx -> handlers.handleGetSnapshotInfo()));
        get("/api/v1/multi/snapshot-info",
                counted("getSnapshotInfoMulti", ctx -> handlers.handleGetSnapshotInfoMulti()));
        get("/api/v1/aeron-counters", counted("getAeronCounters", ctx -> handlers.handleGetAeronCounters()));
        post("/api/v1/snapshot", counted("takeSnapshot", ctx -> handlers.handleSnapshot()));
        post("/api/v1/multi/snapshot", counted("takeSnapshotMulti", ctx -> handlers.handleSnapshotMulti()));
        post("/api/v1/snapshot-and-purge", counted("snapshotAndPurge", ctx -> handlers.handleSnapshotAndPurge()));
        post("/api/v1/multi/snapshot-and-purge",
                counted("snapshotAndPurgeMulti", ctx -> handlers.handleSnapshotAndPurgeMulti()));
        post("/api/v1/shutdown", counted("shutdownCluster", ctx -> handlers.handleShutdown()));
    }

    public static void main(String[] args) {
        var config = FanoutConfig.fromEnv();
        BOUND_PORT = start(config);
    }

    /**
     * Start the aggregator with the given configuration.
     *
     * @param cfg the runtime configuration.
     * @return the bound HTTP port.
     */
    public static int start(FanoutConfig cfg) {
        config = cfg;
        var adminGateways = cfg.adminGateways().endpoints();
        var infoGateways = cfg.infoGateways().endpoints();
        log.info("Starting HTTP fan-out aggregator over {} admin gateway(s): {}; {} info gateway(s): {}",
                adminGateways.size(), adminGateways, infoGateways.size(), infoGateways);
        if (adminGateways.isEmpty()) {
            log.warn("No GATEWAY_ADDRESSES configured - fan-out responses will be empty until gateways are set.");
        }
        if (infoGateways.isEmpty()) {
            log.warn("No GATEWAY_INFO_ADDRESSES configured - /gatewayInfo will be empty until gateways are set.");
        }

        var mapper = new ObjectMapper();
        var client = new GatewayFanoutClient(cfg.adminGateways(), cfg.requestTimeout(), mapper);
        var infoClient = new GatewayFanoutClient(cfg.infoGateways(), cfg.requestTimeout(), mapper);
        handlers = new FanoutRouteHandlers(client, infoClient);

        initMetrics();

        int port = startHTTPServer(cfg.port());
        BOUND_PORT = port;
        log.info("Started HTTP fan-out aggregator on port {}", port);
        return port;
    }

    /**
     * Build the Micrometer registry that backs {@code /prometheus} and the per-operation fan-out
     * counters, binding the JVM/process meters and the common application tag. Replaces Javalin's
     * Micrometer plugin with the manual wiring Jooby needs, mirroring {@code http-server-jooby}.
     */
    private static void initMetrics() {
        registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().commonTags("application", "aeron-cache-http-fanout");
        metrics = new FanoutMetrics(registry);
        new ClassLoaderMetrics().bindTo(registry);
        new JvmMemoryMetrics().bindTo(registry);
        new JvmGcMetrics().bindTo(registry);
        new JvmThreadMetrics().bindTo(registry);
        new UptimeMetrics().bindTo(registry);
        new ProcessorMetrics().bindTo(registry);
    }

    /**
     * Start the Jooby HTTP server on Netty and return the bound port (the ephemeral port when {@code port}
     * is 0). Mirrors the SSE/HTTP gateways' bootstrap.
     *
     * @param port the port to bind, or 0 for an ephemeral port.
     * @return the bound port.
     */
    private static int startHTTPServer(int port) {
        var serverOptions = new ServerOptions()
                .setPort(port)
                .setMaxRequestSize(MAX_REQUEST_SIZE_BYTES);
        var nettyServer = new NettyServer(serverOptions);
        runApp(new String[]{}, nettyServer, FanoutHttpApplication::new);
        log.info("Launched HTTP fan-out interface on port {}", serverOptions.getPort());
        return serverOptions.getPort();
    }

    /**
     * Install the CORS filter for the aggregator's web interface. Jooby's {@link CorsHandler} reads the
     * Origin header via a throwing accessor, allocating a stack trace on every request without one; gate it
     * on a cheap non-throwing presence check so only genuine cross-origin requests (and OPTIONS preflights)
     * enter the handler, mirroring {@code http-server-jooby}.
     */
    private void installCors() {
        CorsHandler corsHandler = new CorsHandler(new Cors().setOrigin(config.corsOrigins()));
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
     * Wrap a handler so each invocation records one {@code aeroncache_fanout_operations_total} count
     * tagged with the given operation.
     *
     * @param operation the operation name.
     * @param delegate  the handler to invoke.
     * @return the wrapped handler.
     */
    private static Route.Handler counted(String operation, Route.Handler delegate) {
        return ctx -> {
            metrics.recordOperation(operation);
            return delegate.apply(ctx);
        };
    }

    /** The aggregator is live as soon as its HTTP interface is up; it holds no cluster connection. */
    private static Object handleLiveness(Context ctx) {
        ctx.setResponseCode(200);
        return "Live";
    }

    /** The aggregator is ready as soon as its HTTP interface is up; downstream gateways are per-request. */
    private static Object handleReadiness(Context ctx) {
        ctx.setResponseCode(200);
        return "Ready";
    }
}
