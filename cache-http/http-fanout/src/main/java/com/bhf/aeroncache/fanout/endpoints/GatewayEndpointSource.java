package com.bhf.aeroncache.fanout.endpoints;

import java.util.List;

/**
 * Supplies the set of downstream gateway base URLs the aggregator fans a request out to.
 *
 * <p>Introduced so the aggregator is not tied to a single static source of endpoints: the shipped
 * {@link EnvGatewayEndpointSource} resolves them from an environment variable, but a future
 * implementation could discover them dynamically (for example by scraping Kubernetes pod
 * annotations) without any change to {@link com.bhf.aeroncache.fanout.client.GatewayFanoutClient} or
 * the handlers that use it.
 *
 * <p>{@link #endpoints()} is consulted once per fan-out rather than captured once at construction, so
 * a dynamic source can change the target set at runtime. Implementations must be cheap and
 * thread-safe, as it is called on the request path.
 */
public interface GatewayEndpointSource {

    /**
     * The current downstream gateway base URLs to fan out to, normalised (scheme present, no trailing
     * slash) and in a stable order.
     *
     * @return the gateway base URLs; empty when none are configured or discovered.
     */
    List<String> endpoints();
}
