package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.application.ephemeral.EphemeralCacheApplication;
import com.bhf.aeroncache.gateway.application.GatewayApplication;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import org.agrona.concurrent.AgentRunner;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.util.List;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Verifies that the gateway notices its <em>ephemeral</em> cache going away and coming back, treating it as a
 * lost backend connection just as it does for a cluster: not ready, near cache cleared and clients dropped.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Gateway embedded backend restart (ephemeral cache)")
class GatewayEphemeralBackendRestartTest {

    private static final String READINESS = "/readiness";
    private static final String NEAR_CACHES_ENDPOINT = "/api/v1/near/caches";

    private final GatewayClientHarness harness = new GatewayClientHarness("restart");

    private AgentRunner ephemeralCache;
    private int gatewayHttpPort;

    @BeforeAll
    void startBackendAndClient() throws Exception {
        ephemeralCache = startEphemeralCache();
        gatewayHttpPort = GatewayApplication.start(0, false, true);
        awaitReadiness(200);
        harness.start();
    }

    @AfterAll
    void stopClient() {
        harness.stop();
        // The in-process backend and gateway are torn down when the (forked) test JVM exits.
    }

    @Test
    @DisplayName("Should drop clients and the near cache when the ephemeral cache is lost, then serve again once it is back")
    void shouldReportLossAndRecover() throws Exception {
        // Arrange: a client with a live hydrating subscription, which also warms the near cache.
        var cacheId = GatewayClientHarness.uniqueCache("ephemeral-restart");
        seedCache(harness, cacheId, "Before");
        subscribe(harness, cacheId);
        await().atMost(30, SECONDS).until(() -> harness.hydrated(cacheId, "Before", "Value"));

        // Act: the ephemeral cache goes away.
        ephemeralCache.close();

        // Assert: the gateway reports it, drops the client and discards its local copy.
        awaitReadiness(503);
        await().atMost(30, SECONDS).until(() -> !harness.client.isConnected());
        RestAssured.given().port(gatewayHttpPort).accept(ContentType.JSON)
                .when().get(NEAR_CACHES_ENDPOINT)
                .then().assertThat()
                .statusCode(200)
                .body("cacheId", Matchers.not(Matchers.hasItem(cacheId)));

        // Act: a new, empty ephemeral cache starts, and a client connects.
        ephemeralCache = startEphemeralCache();
        awaitReadiness(200);
        var reconnected = new GatewayClientHarness("reconnected");
        try {
            reconnected.start();
            seedCache(reconnected, cacheId, "After");
            subscribe(reconnected, cacheId);

            // Assert: it is hydrated from the new cache only, and receives live updates.
            await().atMost(30, SECONDS).until(() -> reconnected.hydrated(cacheId, "After", "Value"));
            addEntry(reconnected, cacheId, "Live");
            await().atMost(30, SECONDS).until(() -> reconnected.streamed(UpdateEventType.ADD_ITEM, cacheId, "Live"));
            assertFalse(reconnected.hydrated(cacheId, "Before", "Value"));
        } finally {
            reconnected.stop();
        }
    }

    private static AgentRunner startEphemeralCache() {
        return EphemeralCacheApplication.start("0.0.0.0:8075", "localhost:8076", 200, 201, false);
    }

    private void awaitReadiness(int statusCode) {
        await().atMost(60, SECONDS).untilAsserted(() ->
                RestAssured.given().port(gatewayHttpPort)
                        .when().get(READINESS)
                        .then().assertThat().statusCode(statusCode));
    }

    private static void seedCache(GatewayClientHarness client, String cacheId, String key) {
        var createCorr = GatewayClientHarness.correlationId();
        client.client.createCache(createCorr, cacheId);
        client.awaitCommandSuccess(createCorr);
        addEntry(client, cacheId, key);
    }

    private static void addEntry(GatewayClientHarness client, String cacheId, String key) {
        var addCorr = GatewayClientHarness.correlationId();
        client.client.addEntry(addCorr, cacheId, key, "Value", GatewayClientHarness.TTL_NONE);
        client.awaitCommandSuccess(addCorr);
    }

    private static void subscribe(GatewayClientHarness client, String cacheId) {
        var subCorr = GatewayClientHarness.correlationId();
        client.client.subscribe(subCorr, List.of(cacheId), true, false);
        client.awaitSubscribeAck(subCorr);
    }
}
