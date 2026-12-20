package com.bhf.aeroncache.fanout.metrics;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Verifies the fan-out operation counter: each {@code recordOperation} call increments a single
 * {@code aeroncache_fanout_operations_total} series tagged with the operation, and distinct operations
 * get distinct series (the {@code computeIfAbsent} registration de-dupes per operation).
 */
class FanoutMetricsTest {

    private static final String OPERATIONS_TOTAL = "aeroncache_fanout_operations_total";

    @Test
    void recordsOneCountPerInvocationOnASingleSeriesPerOperation() {
        // Arrange
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new FanoutMetrics(registry);

        // Act - the same operation recorded twice.
        metrics.recordOperation("getCaches");
        metrics.recordOperation("getCaches");

        // Assert - one counter for the operation, count 2.
        assertEquals(2.0,
                registry.get(OPERATIONS_TOTAL).tag("operation", "getCaches").counter().count());
    }

    @Test
    void keepsADistinctCounterPerOperation() {
        // Arrange
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new FanoutMetrics(registry);

        // Act
        metrics.recordOperation("getCaches");
        metrics.recordOperation("takeSnapshot");
        metrics.recordOperation("takeSnapshot");

        // Assert - each operation is its own series with its own count.
        assertEquals(1.0,
                registry.get(OPERATIONS_TOTAL).tag("operation", "getCaches").counter().count());
        assertEquals(2.0,
                registry.get(OPERATIONS_TOTAL).tag("operation", "takeSnapshot").counter().count());
    }

    @Test
    void exposesTheBackingRegistry() {
        // Arrange
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var metrics = new FanoutMetrics(registry);

        // Assert - the application binds JVM/process meters and scrapes through this same registry.
        assertSame(registry, metrics.registry());
    }
}
