package com.bhf.aeroncache.http.responses;

import java.util.List;

/**
 * The gateway's own client/public-facing API connection details.
 *
 * @param protocol     the client-facing protocol label ({@code REST}, {@code WEBSOCKET}, {@code SSE}, {@code AERON}).
 * @param boundPort    the port this gateway's HTTP server is bound to (the port serving {@code /gatewayInfo});
 *                     for the Aeron gateway this is the HTTP health port, with the Aeron transport in {@link #aeron}.
 * @param pathPrefixes the client-facing route prefixes exposed by this gateway (empty for the Aeron gateway).
 * @param capabilities the protocol-specific capabilities this gateway supports, e.g. {@code bulkOps},
 *                     {@code bidi}, {@code hydrate}, {@code nearCache}.
 * @param aeron        the Aeron transport details, populated only for the Aeron gateway, otherwise {@code null}.
 */
public record GatewayApiInfo(String protocol,
                             int boundPort,
                             List<String> pathPrefixes,
                             List<String> capabilities,
                             GatewayAeronApiInfo aeron) {

    /**
     * Build the API descriptor for an HTTP-surface gateway (HTTP, WS, SSE) with no Aeron transport.
     *
     * @param protocol     the client-facing protocol label.
     * @param boundPort    the bound HTTP port.
     * @param pathPrefixes the client-facing route prefixes.
     * @param capabilities the supported capabilities.
     * @return the API descriptor with no Aeron details.
     */
    public static GatewayApiInfo http(String protocol, int boundPort, List<String> pathPrefixes, List<String> capabilities) {
        return new GatewayApiInfo(protocol, boundPort, pathPrefixes, capabilities, null);
    }
}
