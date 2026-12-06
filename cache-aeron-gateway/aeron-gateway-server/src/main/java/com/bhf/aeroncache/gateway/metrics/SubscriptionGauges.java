package com.bhf.aeroncache.gateway.metrics;

import io.aeron.Counter;

/**
 * Per-domain subscription gauges held by {@link AeronCounterGatewayMetrics}, registered lazily on the first
 * {@link AeronCounterGatewayMetrics#setSubscriptions} call for a domain. One set of counters (whole, keyed,
 * subscribers) per cache domain (cache / counters).
 */
record SubscriptionGauges(Counter whole, Counter keyed, Counter subscribers) {
}
