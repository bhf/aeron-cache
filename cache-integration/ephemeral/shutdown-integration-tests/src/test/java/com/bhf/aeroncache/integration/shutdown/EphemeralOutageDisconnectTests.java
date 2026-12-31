package com.bhf.aeroncache.integration.shutdown;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.integration.BackendTestLauncher;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.CacheTestEndpoints;
import com.bhf.aeroncache.integration.config.SSECacheTestEndpoints;
import com.bhf.aeroncache.integration.config.TestEndpointsProvider;
import com.bhf.aeroncache.integration.config.WSCacheTestEndpoints;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import com.bhf.aeroncache.integration.utils.ContainerRestartUtils;
import io.restassured.RestAssured;
import org.awaitility.Awaitility;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/**
 * Integration test to verify that losing the ephemeral cache is reported to clients that were already connected,
 * as it is for a cluster: their streams are closed and every interface becomes not ready until the cache is back.
 */
@ExtendWith(BackendTestLauncher.class)
@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = false, useTestContainersEnvironment = true)
class EphemeralOutageDisconnectTests {

    private static final String KNOWN_CACHE_ID = "EphemeralOutage";
    private static final int TRY_AGAIN_LATER = 1013;
    private static final long TIMEOUT_SECONDS = 60;
    private final TestEndpointsProvider endpointsProvider = new CacheTestEndpoints();

    @Test
    @DisplayName("Should close open WS and SSE streams and report not ready when the ephemeral cache is lost")
    @HappyPath
    void shouldDisconnectStreamsOnCacheLoss(BackendTestResource backend) {
        // Arrange: a WS and an SSE stream, open and subscribed before the outage
        CacheTestUtils.createCache(KNOWN_CACHE_ID, backend, endpointsProvider);
        var client = HttpClient.newHttpClient();
        var wsSubscribed = new CompletableFuture<Void>();
        var wsClosed = new CompletableFuture<Integer>();
        client.newWebSocketBuilder().buildAsync(URI.create(backend.getBaseWsUri() + ":" + backend.getWsPort()
                + new WSCacheTestEndpoints().getStreamingApiPrefix() + KNOWN_CACHE_ID), closeRecorder(wsSubscribed, wsClosed)).join();
        var sseSubscribed = new CompletableFuture<Void>();
        var sseClosed = client.sendAsync(HttpRequest.newBuilder(URI.create(backend.getBaseSSEUri() + ":" + backend.getSsePort()
                        + new SSECacheTestEndpoints().getStreamingApiPrefix() + KNOWN_CACHE_ID)).build(), HttpResponse.BodyHandlers.ofLines())
                .thenAcceptAsync(response -> response.body().forEach(line -> sseSubscribed.complete(null)));
        CompletableFuture.allOf(wsSubscribed, sseSubscribed).orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).join();

        // Act: the cache goes away
        ContainerRestartUtils.stopEphemeralContainers(backend);

        // Assert: both streams are closed and every interface is not ready
        MatcherAssert.assertThat(wsClosed.orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).join(), Matchers.is(TRY_AGAIN_LATER));
        // The server ending the stream may surface as end-of-body or as an error, either of which completes it
        Awaitility.await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS).until(sseClosed::isDone);
        awaitNotReady(backend.getBaseHttpUri(), backend.getHttpPort());
        awaitNotReady(backend.getBaseWsUri().replace("ws://", "http://"), backend.getWsPort());
        awaitNotReady(backend.getBaseSSEUri(), backend.getSsePort());

        // Act: the cache comes back
        ContainerRestartUtils.awaitEphemeralAeronCacheClusterRestart(backend);

        // Assert: every interface recovers without being restarted
        ContainerRestartUtils.awaitHTTPReadiness(backend);
        ContainerRestartUtils.awaitWSReadiness(backend);
        ContainerRestartUtils.awaitSSEReadiness(backend);
    }

    private static void awaitNotReady(String host, int port) {
        Awaitility.await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS).until(() ->
                RestAssured.given().baseUri(host).port(port).get("/readiness/").statusCode() == 503);
    }

    private static WebSocket.Listener closeRecorder(CompletableFuture<Void> subscribed, CompletableFuture<Integer> closed) {
        return new WebSocket.Listener() {
            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                subscribed.complete(null);
                webSocket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                closed.complete(statusCode);
                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                closed.completeExceptionally(error);
            }
        };
    }
}
