package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;

/** A whole-cache subscriber riding a priming cache, to be hydrated through its egress sink once the prime lands. */
public record DeferredHydration(String cacheId, String requestId, GatewaySessionSink egress) {
}
