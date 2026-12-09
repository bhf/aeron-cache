package com.bhf.aeroncache.http.responses;

/**
 * The gateway interfaces that expose a {@code /gatewayInfo} endpoint, each carrying the protocol
 * label reported to clients. The client-facing transport for {@link #AERON} is Aeron rather than
 * HTTP; its {@code /gatewayInfo} is served by the gateway's HTTP health server.
 */
public enum GatewayType {

    HTTP("REST"),
    WS("WEBSOCKET"),
    SSE("SSE"),
    AERON("AERON");

    private final String protocol;

    GatewayType(String protocol) {
        this.protocol = protocol;
    }

    /** @return the client-facing protocol label for this gateway. */
    public String protocol() {
        return protocol;
    }
}
