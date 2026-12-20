package com.bhf.aeroncache.fanout.client;

import com.bhf.aeroncache.fanout.endpoints.GatewayEndpointSource;
import com.bhf.aeroncache.http.responses.CacheStats;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exercises the fan-out client's request building and per-gateway error handling against a mocked
 * {@link HttpClient}, injected through the package-private test constructor. Every branch of
 * {@code toResult} (2xx parse, non-2xx status, unparseable body, transport failure) is covered, along
 * with GET/POST request shaping and the contract that endpoints are resolved per fan-out.
 */
class GatewayFanoutClientTest {

    private static final TypeReference<CacheStats> STATS = new TypeReference<>() {
    };

    private final ObjectMapper mapper = new ObjectMapper();

    private GatewayFanoutClient clientOver(HttpClient http, String... endpoints) {
        GatewayEndpointSource source = () -> List.of(endpoints);
        return new GatewayFanoutClient(source, Duration.ofSeconds(1), mapper, http);
    }

    private CompletableFuture<HttpResponse<String>> responseFuture(int status, String body) {
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return CompletableFuture.completedFuture(response);
    }

    @Test
    void getAllParsesASuccessfulJsonResponseIntoAnOkResult() throws Exception {
        // Arrange - one gateway returning a well-formed CacheStats body.
        var http = mock(HttpClient.class);
        var stats = new CacheStats(10, 2, 100, 1);
        doReturn(responseFuture(200, mapper.writeValueAsString(stats))).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        var results = client.getAll("/api/v1/stats", STATS);

        // Assert - a single ok result keyed by the gateway, carrying the parsed value.
        assertEquals(1, results.size());
        assertTrue(results.get(0).ok());
        assertEquals("http://g1:7070", results.get(0).gateway());
        assertEquals(stats, results.get(0).value());
    }

    @Test
    void getAllBuildsAGetRequestWithJsonAcceptAndNoBody() {
        // Arrange
        var http = mock(HttpClient.class);
        doReturn(responseFuture(200, "{}")).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        client.getAll("/api/v1/stats", STATS);

        // Assert - GET to base + path, Accept: application/json, no request body, per-request timeout set.
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(captor.capture(), any());
        var request = captor.getValue();
        assertEquals("GET", request.method());
        assertEquals("http://g1:7070/api/v1/stats", request.uri().toString());
        assertEquals("application/json", request.headers().firstValue("Accept").orElseThrow());
        assertTrue(request.bodyPublisher().isEmpty());
        assertEquals(Duration.ofSeconds(1), request.timeout().orElseThrow());
    }

    @Test
    void postAllBuildsAPostRequestWithBodyAndJsonContentType() {
        // Arrange
        var http = mock(HttpClient.class);
        doReturn(responseFuture(200, "{}")).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        client.postAll("/api/v1/snapshot", "{\"k\":1}", STATS);

        // Assert - POST carries the body and Content-Type, and still advertises the JSON Accept header.
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(captor.capture(), any());
        var request = captor.getValue();
        assertEquals("POST", request.method());
        assertEquals("http://g1:7070/api/v1/snapshot", request.uri().toString());
        assertEquals("application/json", request.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("application/json", request.headers().firstValue("Accept").orElseThrow());
        assertTrue(request.bodyPublisher().orElseThrow().contentLength() > 0);
    }

    @Test
    void postAllSendsAnEmptyBodyWhenNoneGiven() {
        // Arrange
        var http = mock(HttpClient.class);
        doReturn(responseFuture(200, "{}")).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act - the gateways build their own clustertools body, so a null fan-out body posts empty.
        client.postAll("/api/v1/snapshot", null, STATS);

        // Assert
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(captor.capture(), any());
        var request = captor.getValue();
        assertEquals("POST", request.method());
        assertEquals(0, request.bodyPublisher().orElseThrow().contentLength());
    }

    @Test
    void nonSuccessStatusBecomesAFailureCarryingTheStatus() {
        // Arrange
        var http = mock(HttpClient.class);
        doReturn(responseFuture(500, "boom")).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        var results = client.getAll("/api/v1/stats", STATS);

        // Assert - a non-2xx response is a failed result, not a parsed one.
        assertFalse(results.get(0).ok());
        assertEquals("status 500", results.get(0).error());
    }

    @Test
    void unparseableBodyBecomesAParseErrorFailure() {
        // Arrange - a 2xx response whose body is not the expected JSON shape.
        var http = mock(HttpClient.class);
        doReturn(responseFuture(200, "not json")).when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        var results = client.getAll("/api/v1/stats", STATS);

        // Assert
        assertFalse(results.get(0).ok());
        assertTrue(results.get(0).error().startsWith("parse error"),
                "expected parse error, got: " + results.get(0).error());
    }

    @Test
    void transportFailureBecomesARequestFailedResult() {
        // Arrange - the send completes exceptionally, as for a refused connection or timeout.
        var http = mock(HttpClient.class);
        doReturn(CompletableFuture.failedFuture(new IOException("Connection refused")))
                .when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070");

        // Act
        var results = client.getAll("/api/v1/stats", STATS);

        // Assert - the whole fan-out does not abort; this gateway degrades to a failed result.
        assertFalse(results.get(0).ok());
        assertTrue(results.get(0).error().startsWith("request failed"),
                "expected request failed, got: " + results.get(0).error());
        assertTrue(results.get(0).error().contains("Connection refused"));
    }

    @Test
    void fanOutReturnsOneResultPerGatewayInOrderMixingSuccessAndFailure() throws Exception {
        // Arrange - the first gateway responds, the second fails to connect.
        var http = mock(HttpClient.class);
        var stats = new CacheStats(1, 1, 1, 0);
        doReturn(responseFuture(200, mapper.writeValueAsString(stats)),
                CompletableFuture.failedFuture(new IOException("down")))
                .when(http).sendAsync(any(), any());
        var client = clientOver(http, "http://g1:7070", "http://g2:7070");

        // Act
        var results = client.getAll("/api/v1/stats", STATS);

        // Assert - one result per gateway, in configured order, each tagged with its own gateway.
        assertEquals(2, results.size());
        assertTrue(results.get(0).ok());
        assertEquals("http://g1:7070", results.get(0).gateway());
        assertFalse(results.get(1).ok());
        assertEquals("http://g2:7070", results.get(1).gateway());
    }

    @Test
    void endpointsAreResolvedOnEachFanOutSoADynamicSourceIsHonoured() {
        // Arrange - a source whose endpoint set changes between calls (e.g. k8s discovery).
        var http = mock(HttpClient.class);
        doReturn(responseFuture(200, "{}")).when(http).sendAsync(any(), any());
        var endpoints = new AtomicReference<>(List.of("http://g1:7070"));
        GatewayEndpointSource source = endpoints::get;
        var client = new GatewayFanoutClient(source, Duration.ofSeconds(1), mapper, http);

        // Act - fan out, grow the set, fan out again.
        var first = client.getAll("/api/v1/stats", STATS);
        endpoints.set(List.of("http://g1:7070", "http://g2:7070"));
        var second = client.getAll("/api/v1/stats", STATS);

        // Assert - the second fan-out picks up the added gateway rather than the set captured at construction.
        assertEquals(1, first.size());
        assertEquals(2, second.size());
        assertEquals(List.of("http://g1:7070", "http://g2:7070"), client.gateways());
    }
}
