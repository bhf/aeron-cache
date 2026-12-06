package com.bhf.aeroncache.gateway.metrics;

import io.aeron.Counter;

/**
 * Per-domain near cache counters held by {@link AeronCounterGatewayMetrics}, registered lazily on the first
 * {@link AeronCounterGatewayMetrics#setNearCache} call for a domain. One set per cache domain.
 * <p>
 * {@code warmCaches} / {@code wholeSubscribers} / {@code keyedSubscribers} / {@code patchSubscribers} are
 * gauges set via {@link AeronCounterGatewayMetrics#setNearCache}; {@code wholeHydrations} /
 * {@code keyedHydrations} are monotonic hit counters incremented via
 * {@link AeronCounterGatewayMetrics#onNearCacheHydrationServed}; {@code wholeSubscriptionsServed} /
 * {@code keyedSubscriptionsServed} are monotonic counters for non-hydrating subscriptions that rode a warm
 * cache, incremented via {@link AeronCounterGatewayMetrics#onNearSubscriptionServed}; {@code patches} holds
 * the synthetic patch counters indexed by {@link NearPatchOutcome#ordinal()}, incremented via
 * {@link AeronCounterGatewayMetrics#onNearPatch}. All are registered together so the counters are allocated
 * at startup on the main thread, not lazily from the egress thread.
 */
record NearCacheGauges(Counter warmCaches, Counter wholeSubscribers, Counter keyedSubscribers,
                       Counter patchSubscribers, Counter wholeHydrations, Counter keyedHydrations,
                       Counter wholeSubscriptionsServed, Counter keyedSubscriptionsServed,
                       Counter[] patches) {
}
