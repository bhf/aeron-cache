package com.bhf.aeroncache.fanout.config;

import com.bhf.aeroncache.fanout.endpoints.EnvGatewayEndpointSource;
import com.bhf.aeroncache.fanout.endpoints.GatewayEndpointSource;
import com.bhf.aeroncache.fanout.endpoints.K8sAnnotationGatewayEndpointSource;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Runtime configuration for the HTTP fan-out aggregator, read from the environment.
 *
 * <p>The aggregator serves two distinct fan-outs, each with its own target set supplied through a
 * {@link GatewayEndpointSource} so the endpoints can later be discovered dynamically rather than only
 * read from the environment:
 * <ul>
 *   <li>{@code adminGateways} - the {@code http-server-javalin} gateways (each in front of its own,
 *       disjoint cache cluster) whose admin/observability endpoints are scattered and gathered. Read
 *       from {@code GATEWAY_ADDRESSES}, mirroring how the HTTP gateway reads {@code CLUSTER_ADDRESSES}.</li>
 *   <li>{@code infoGateways} - every gateway instance across all four interfaces (HTTP, WS, SSE,
 *       AERON), whose static {@code /gatewayInfo} is aggregated into a fleet view. Discovered per
 *       {@code GATEWAY_INFO_DISCOVERY}: {@code env} (the default) reads {@code GATEWAY_INFO_ADDRESSES},
 *       falling back to {@code GATEWAY_ADDRESSES}; {@code k8s} discovers annotated gateway pods via
 *       the Kubernetes API.</li>
 * </ul>
 *
 * @param adminGateways   the source of gateways to scatter admin/observability requests to.
 * @param infoGateways    the source of gateways to scatter {@code /gatewayInfo} requests to.
 * @param port            the port the aggregator's own HTTP interface listens on.
 * @param corsOrigins     the allowed CORS origins for the aggregator's web interface.
 * @param requestTimeout  the per-gateway timeout for a single fan-out call.
 */
public record FanoutConfig(GatewayEndpointSource adminGateways,
                           GatewayEndpointSource infoGateways,
                           int port,
                           List<String> corsOrigins,
                           Duration requestTimeout) {

    /** Environment variable carrying the admin/observability fan-out gateway base URLs. */
    public static final String GATEWAY_ADDRESSES_ENV = "GATEWAY_ADDRESSES";

    /** Environment variable carrying the gateway-info fan-out base URLs (all four interfaces). */
    public static final String GATEWAY_INFO_ADDRESSES_ENV = "GATEWAY_INFO_ADDRESSES";

    /** Environment variable selecting how gateway-info targets are discovered, {@code env} or {@code k8s}. */
    public static final String GATEWAY_INFO_DISCOVERY_ENV = "GATEWAY_INFO_DISCOVERY";

    /** Discovery mode: static environment variable (the default). */
    public static final String DISCOVERY_ENV = "env";

    /** Discovery mode: Kubernetes pod annotations. */
    public static final String DISCOVERY_K8S = "k8s";

    /** Default port for the aggregator's HTTP interface (distinct from the HTTP gateway's 7070). */
    public static final int DEFAULT_PORT = 7071;

    /** Default per-gateway request timeout. */
    public static final long DEFAULT_REQUEST_TIMEOUT_MS = 5_000L;

    /** Default CORS origins (local dev), used when {@code CORS_ALLOWED_ORIGINS} is unset. */
    private static final String DEFAULT_CORS = "http://localhost:3000,http://localhost:3001,"
            + "http://localhost:3002,http://localhost:3003,http://localhost:3004,http://localhost:3005,"
            + "http://localhost";

    /**
     * Build the configuration from the process environment.
     *
     * @return the parsed configuration.
     */
    public static FanoutConfig fromEnv() {
        return fromEnv(System::getenv);
    }

    /**
     * Build the configuration from an arbitrary environment lookup, for testing.
     *
     * @param env the environment lookup.
     * @return the parsed configuration.
     */
    public static FanoutConfig fromEnv(Function<String, String> env) {
        var adminGateways = EnvGatewayEndpointSource.fromEnv(env, GATEWAY_ADDRESSES_ENV, null);
        var infoGateways = infoGatewaySource(env);

        var portStr = env.apply("HTTP_PORT");
        int port = portStr == null || portStr.isBlank() ? DEFAULT_PORT : Integer.parseInt(portStr.trim());

        var corsStr = env.apply("CORS_ALLOWED_ORIGINS");
        var corsOrigins = splitCsv(corsStr == null || corsStr.isBlank() ? DEFAULT_CORS : corsStr);

        var timeoutStr = env.apply("REQUEST_TIMEOUT_MS");
        long timeoutMs = timeoutStr == null || timeoutStr.isBlank()
                ? DEFAULT_REQUEST_TIMEOUT_MS
                : Long.parseLong(timeoutStr.trim());

        return new FanoutConfig(adminGateways, infoGateways, port, corsOrigins, Duration.ofMillis(timeoutMs));
    }

    /**
     * Select the gateway-info endpoint source: Kubernetes pod-annotation discovery when
     * {@code GATEWAY_INFO_DISCOVERY=k8s}, otherwise the static {@code GATEWAY_INFO_ADDRESSES} list
     * (falling back to {@code GATEWAY_ADDRESSES}).
     *
     * @param env the environment lookup.
     * @return the info-gateway endpoint source.
     */
    private static GatewayEndpointSource infoGatewaySource(Function<String, String> env) {
        var mode = env.apply(GATEWAY_INFO_DISCOVERY_ENV);
        if (mode != null && DISCOVERY_K8S.equalsIgnoreCase(mode.trim())) {
            return K8sAnnotationGatewayEndpointSource.fromEnv(env);
        }
        return EnvGatewayEndpointSource.fromEnv(env, GATEWAY_INFO_ADDRESSES_ENV, GATEWAY_ADDRESSES_ENV);
    }

    private static List<String> splitCsv(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
