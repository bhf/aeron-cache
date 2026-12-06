package com.bhf.aeroncache.gateway.services;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.models.requests.SubscriptionMode;

import java.util.List;

/**
 * Fan-out subscription service for the gateway. A single cluster subscription per
 * cache is shared across all connected gateway client sessions.
 */
public interface GatewaySubscriptions {

    /**
     * Subscribe a gateway client session to streaming updates for the given caches.
     *
     * @param cluster      The cluster to use.
     * @param ingress      The callbacks invoked on the ingress agent thread (see {@link GatewaySessionSink}).
     * @param egress       The callbacks invoked on the cluster egress thread (see {@link GatewaySessionSink}).
     * @param cacheIds     The caches to subscribe to.
     * @param sessionId    The gateway client session ID (image correlation id).
     * @param requestId    The request ID.
     * @param sendSnapshot Whether to request initial state hydration.
     */
    void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                          List<String> cacheIds, String sessionId, String requestId, boolean sendSnapshot);

    /**
     * Subscribe a gateway client session to streaming updates for specific keys and a specific mode.
     *
     * @param cluster      The cluster to use.
     * @param ingress      The callbacks invoked on the ingress agent thread (see {@link GatewaySessionSink}).
     * @param egress       The callbacks invoked on the cluster egress thread (see {@link GatewaySessionSink}).
     * @param cacheIds     The caches to subscribe to (parallel to {@code keys}).
     * @param keys         The keys parallel to {@code cacheIds}; a {@code null} entry (or {@code null}
     *                     list) denotes a whole-cache subscription for that cache.
     * @param mode         The subscription mode ({@link SubscriptionMode#FULL} or {@link SubscriptionMode#PATCH}).
     * @param sessionId    The gateway client session ID (image correlation id).
     * @param requestId    The request ID.
     * @param sendSnapshot Whether to request initial state hydration.
     */
    void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                          List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                          String requestId, boolean sendSnapshot);
}
