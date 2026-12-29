package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The seam the per-concern gateway e2e test mixins share. Each mixin is a JUnit 5 test interface carrying
 * {@code @Test default} methods for one slice of the gateway's behaviour; they reach the live
 * {@link GatewayClientHarness} through {@link #harness()}, which the concrete test class supplies.
 * <p>
 * The {@code default} methods below simply forward to the harness so the test bodies read as
 * {@code client().createCache(...)}, {@code awaitCommandSuccess(...)}, {@code uniqueCache(...)} rather than
 * threading {@code harness().} through every call.
 */
interface GatewayEndToEndTestSupport {

    long TTL_NONE = GatewayClientHarness.TTL_NONE;
    long TTL_SCHEDULED = GatewayClientHarness.TTL_SCHEDULED;

    /** The live client harness for the concrete test instance. */
    GatewayClientHarness harness();

    default GatewayClient client() {
        return harness().client;
    }

    default RecordingListener listener() {
        return harness().listener;
    }

    default void awaitCommandSuccess(String correlationId) {
        harness().awaitCommandSuccess(correlationId);
    }

    default void awaitSubscribeAck(String correlationId) {
        harness().awaitSubscribeAck(correlationId);
    }

    default boolean hydrated(String cacheId, String key, String value) {
        return harness().hydrated(cacheId, key, value);
    }

    default boolean streamed(UpdateEventType eventType, String cacheId, String key) {
        return harness().streamed(eventType, cacheId, key);
    }

    /** The values streamed so far for one key, in arrival order. */
    default List<String> streamedValues(String cacheId, String key) {
        return listener().streamUpdates.stream()
                .filter(update -> cacheId.equals(update.cacheId()) && key.equals(update.key()))
                .map(RecordingListener.StreamUpdate::value)
                .toList();
    }

    default boolean streamedCacheEvent(UpdateEventType eventType, String cacheId) {
        return harness().streamedCacheEvent(eventType, cacheId);
    }

    default Optional<GatewayStat> statFor(String statsCorr, String cacheId) {
        return harness().statFor(statsCorr, cacheId);
    }

    default Map<String, String> fetchEntries(String cacheId) {
        return harness().fetchEntries(cacheId);
    }

    default String uniqueCache(String prefix) {
        return GatewayClientHarness.uniqueCache(prefix);
    }

    default String correlationId() {
        return GatewayClientHarness.correlationId();
    }
}
