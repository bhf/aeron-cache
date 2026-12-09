package com.bhf.aeroncache.http.responses;

/**
 * Pointers to this gateway's health and metrics endpoints, so {@code /gatewayInfo} doubles as a
 * discovery root.
 *
 * @param liveness   the liveness probe path.
 * @param readiness  the readiness probe path.
 * @param prometheus the Prometheus scrape path.
 */
public record GatewayObservabilityInfo(String liveness,
                                       String readiness,
                                       String prometheus) {

    /** The liveness/readiness/prometheus paths shared by every gateway. */
    public static GatewayObservabilityInfo standard() {
        return new GatewayObservabilityInfo("/liveness/", "/readiness/", "/prometheus");
    }
}
