package com.bhf.aeroncache.fanout.config;

import com.bhf.aeroncache.fanout.endpoints.EnvGatewayEndpointSource;
import com.bhf.aeroncache.fanout.endpoints.K8sAnnotationGatewayEndpointSource;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Verifies that {@link FanoutConfig#fromEnv} wires the admin and gateway-info endpoint sources from
 * their respective environment variables, including the info source's fallback to {@code GATEWAY_ADDRESSES}.
 */
class FanoutConfigTest {

    @Test
    void infoGatewaysUseDedicatedVarWhenSet() {
        // Arrange - distinct admin and info target sets.
        var env = Map.of(
                "GATEWAY_ADDRESSES", "http://cache-http-a:7070,http://cache-http-b:7070",
                "GATEWAY_INFO_ADDRESSES", "http://cache-http-a:7070,http://cache-ws-a:7071,http://cache-sse-a:7072");

        // Act
        var config = FanoutConfig.fromEnv(env::get);

        // Assert - each source resolves its own var.
        assertEquals(List.of("http://cache-http-a:7070", "http://cache-http-b:7070"),
                config.adminGateways().endpoints());
        assertEquals(List.of("http://cache-http-a:7070", "http://cache-ws-a:7071", "http://cache-sse-a:7072"),
                config.infoGateways().endpoints());
    }

    @Test
    void infoGatewaysFallBackToAdminAddressesWhenInfoVarUnset() {
        // Arrange - only GATEWAY_ADDRESSES is set.
        var env = Map.of("GATEWAY_ADDRESSES", "http://cache-http-a:7070");

        // Act
        var config = FanoutConfig.fromEnv(env::get);

        // Assert - the info source falls back to the admin addresses, so info fan-out still works.
        assertEquals(List.of("http://cache-http-a:7070"), config.infoGateways().endpoints());
    }

    @Test
    void infoGatewaysUseK8sDiscoveryWhenSelected() {
        // Arrange - k8s discovery mode selected (case-insensitively).
        var env = Map.of(
                "GATEWAY_ADDRESSES", "http://cache-http-a:7070",
                "GATEWAY_INFO_DISCOVERY", "K8S");

        // Act
        var config = FanoutConfig.fromEnv(env::get);

        // Assert - the info source is the k8s one, while admin stays env-based. No client is built here.
        assertInstanceOf(K8sAnnotationGatewayEndpointSource.class, config.infoGateways());
        assertInstanceOf(EnvGatewayEndpointSource.class, config.adminGateways());
    }

    @Test
    void infoGatewaysDefaultToEnvDiscovery() {
        // Arrange - no discovery var set.
        var env = Map.of("GATEWAY_INFO_ADDRESSES", "http://cache-ws-a:7071");

        // Act
        var config = FanoutConfig.fromEnv(env::get);

        // Assert - defaults to the static env source.
        assertInstanceOf(EnvGatewayEndpointSource.class, config.infoGateways());
    }

    @Test
    void portCorsAndTimeoutFallBackToDefaultsWhenUnset() {
        // Arrange - nothing set in the environment.
        var config = FanoutConfig.fromEnv(key -> null);

        // Assert - the documented defaults apply, and the default CORS list is non-empty for local dev.
        assertEquals(FanoutConfig.DEFAULT_PORT, config.port());
        assertEquals(Duration.ofMillis(FanoutConfig.DEFAULT_REQUEST_TIMEOUT_MS), config.requestTimeout());
        assertFalse(config.corsOrigins().isEmpty());
    }

    @Test
    void portCorsAndTimeoutAreParsedFromTheEnvironmentWhenSet() {
        // Arrange - explicit overrides, with CORS entries padded to exercise trimming.
        var env = Map.of(
                "HTTP_PORT", "9090",
                "REQUEST_TIMEOUT_MS", "1234",
                "CORS_ALLOWED_ORIGINS", "http://a.example , http://b.example");

        // Act
        var config = FanoutConfig.fromEnv(env::get);

        // Assert
        assertEquals(9090, config.port());
        assertEquals(Duration.ofMillis(1234), config.requestTimeout());
        assertEquals(List.of("http://a.example", "http://b.example"), config.corsOrigins());
    }
}
