package com.bhf.aeroncache.http.responses;

/**
 * Static metadata about a gateway, served by its {@code GET /gatewayInfo} endpoint. Every field is
 * resolved once at startup from configuration (environment) and the gateway's own wiring, so the
 * response is stable for the life of the process and safe to cache. Live health (connection state,
 * leadership, uptime) is deliberately excluded and reported by the readiness probe instead.
 *
 * @param gatewayType          the gateway interface, {@code HTTP}, {@code WS}, {@code SSE} or {@code AERON}.
 * @param description          an operator-supplied free-text label ({@code GATEWAY_DESCRIPTION}), or {@code null}.
 * @param instance             identity of this running instance.
 * @param mode                 the deployment mode, {@code CLUSTERED} or {@code EPHEMERAL}.
 * @param nearCacheEnabled     whether near caching is enabled on this gateway (reads are served locally).
 * @param dynamicCacheCreation whether caches are created on demand ({@code DYNAMIC_CACHE_CREATION}).
 * @param api                  this gateway's own client/public-facing API connection details.
 * @param backend              how this gateway connects to its backend cache.
 * @param observability        pointers to this gateway's health and metrics endpoints.
 */
public record GatewayInfo(String gatewayType,
                          String description,
                          GatewayInstanceInfo instance,
                          String mode,
                          boolean nearCacheEnabled,
                          boolean dynamicCacheCreation,
                          GatewayApiInfo api,
                          GatewayBackendInfo backend,
                          GatewayObservabilityInfo observability) {
}
