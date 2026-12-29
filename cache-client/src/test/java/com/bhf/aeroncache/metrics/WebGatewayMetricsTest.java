package com.bhf.aeroncache.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WebGatewayMetricsTest {

    @Test
    @DisplayName("Should count each operation separately, sharing its counter with others on the same registry")
    void shouldCountEachOperation() {
        var registry = new SimpleMeterRegistry();
        var sut = new WebGatewayMetrics(registry);
        var other = new WebGatewayMetrics(registry);

        for (int i = 0; i < 5; i++) {
            sut.recordOperation("get");
        }
        sut.recordOperation("put");
        other.recordOperation("get");

        assertEquals(6, registry.get(WebGatewayMetrics.OPERATIONS_TOTAL).tag("operation", "get").counter().count());
        assertEquals(1, registry.get(WebGatewayMetrics.OPERATIONS_TOTAL).tag("operation", "put").counter().count());
    }
}
