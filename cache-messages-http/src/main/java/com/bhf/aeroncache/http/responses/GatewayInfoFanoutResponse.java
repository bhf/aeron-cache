package com.bhf.aeroncache.http.responses;

import java.util.List;

/**
 * The aggregate of every gateway's static {@code /gatewayInfo}, served by the fan-out aggregator's own
 * {@code /gatewayInfo} endpoint. Unlike the cache-admin aggregations there is nothing to merge - each
 * gateway describes a distinct instance - so the response is a per-gateway list with a small summary,
 * mirroring the fan-out's other per-backend {@code /api/v1/multi/...} endpoints.
 *
 * @param total     the number of gateways fanned out to.
 * @param reachable the number that returned a parseable {@code /gatewayInfo}.
 * @param gateways  one entry per gateway, in configured order; an unreachable gateway has {@code ok=false}.
 */
public record GatewayInfoFanoutResponse(int total, int reachable, List<Entry> gateways) {

    /**
     * One gateway's contribution to the fleet view.
     *
     * @param gateway the gateway base URL fanned out to.
     * @param ok      whether the gateway returned a parseable {@code /gatewayInfo}.
     * @param info    the gateway's static info, or {@code null} when {@code ok} is false.
     * @param error   the failure reason, or {@code null} when {@code ok} is true.
     */
    public record Entry(String gateway, boolean ok, GatewayInfo info, String error) {
    }
}
