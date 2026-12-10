package com.bhf.aeroncache.fanout.endpoints;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link EnvGatewayEndpointSource} CSV parsing, base-URL normalisation and the fallback to a
 * secondary environment variable.
 */
class EnvGatewayEndpointSourceTest {

    @Test
    void splitsTrimsAndNormalisesEndpoints() {
        // Arrange - a CSV with whitespace, a missing scheme and a trailing slash.
        var env = Map.of("GATEWAY_INFO_ADDRESSES",
                " http://a:7070 , b:7071/ , https://c:7072 ");

        // Act
        var endpoints = EnvGatewayEndpointSource
                .fromEnv(env::get, "GATEWAY_INFO_ADDRESSES", null)
                .endpoints();

        // Assert - scheme defaulted to http, trailing slash stripped, order preserved.
        assertEquals(List.of("http://a:7070", "http://b:7071", "https://c:7072"), endpoints);
    }

    @Test
    void fallsBackToSecondaryVarWhenPrimaryUnset() {
        // Arrange - only the fallback var is set.
        var env = Map.of("GATEWAY_ADDRESSES", "http://a:7070");

        // Act
        var endpoints = EnvGatewayEndpointSource
                .fromEnv(env::get, "GATEWAY_INFO_ADDRESSES", "GATEWAY_ADDRESSES")
                .endpoints();

        // Assert - the fallback supplies the endpoints.
        assertEquals(List.of("http://a:7070"), endpoints);
    }

    @Test
    void primaryTakesPrecedenceOverFallbackWhenBothSet() {
        // Arrange - both vars set to different values.
        var env = Map.of(
                "GATEWAY_INFO_ADDRESSES", "http://info:7070",
                "GATEWAY_ADDRESSES", "http://admin:7070");

        // Act
        var endpoints = EnvGatewayEndpointSource
                .fromEnv(env::get, "GATEWAY_INFO_ADDRESSES", "GATEWAY_ADDRESSES")
                .endpoints();

        // Assert - the primary var wins.
        assertEquals(List.of("http://info:7070"), endpoints);
    }

    @Test
    void emptyWhenNeitherVarSet() {
        // Arrange - an environment with neither var present.
        var env = Map.<String, String>of();

        // Act
        var endpoints = EnvGatewayEndpointSource
                .fromEnv(env::get, "GATEWAY_INFO_ADDRESSES", "GATEWAY_ADDRESSES")
                .endpoints();

        // Assert - no endpoints, rather than a null or a blank entry.
        assertTrue(endpoints.isEmpty());
    }
}
