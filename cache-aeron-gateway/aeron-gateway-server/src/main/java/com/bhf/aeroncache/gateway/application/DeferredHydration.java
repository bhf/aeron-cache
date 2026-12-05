package com.bhf.aeroncache.gateway.application;

/** A whole-cache subscriber riding a priming cache, to be hydrated through its egress sink once the prime lands. */
record DeferredHydration(String cacheId, String requestId, GatewaySessionSink egress) {
}
