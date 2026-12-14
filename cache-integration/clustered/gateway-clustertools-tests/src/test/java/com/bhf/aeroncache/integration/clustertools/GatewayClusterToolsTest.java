package com.bhf.aeroncache.integration.clustertools;

import com.bhf.aeroncache.integration.snapshot.SnapshotClusterHarness;
import com.bhf.aeroncache.integration.snapshot.SnapshotClusterHarness.LiveGatewayCluster;
import com.bhf.aeroncache.integration.snapshot.SnapshotFixture;
import com.bhf.aeroncache.integration.snapshot.SnapshotHttp;
import com.bhf.aeroncache.integration.snapshot.SnapshotHttp.GatewayResponse;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Covers the HTTP gateway's cluster-tools fan-out endpoints - {@code GET /api/v1/aeron-counters},
 * {@code GET /api/v1/snapshot-info} and {@code POST /api/v1/snapshot-and-purge} - which the existing
 * snapshot suites never exercise because they call the clustertools sidecar's own
 * {@code /api/v1/clustertools/*} endpoints directly, bypassing the gateway handlers.
 *
 * <p>The topology is a single clustered node, its co-located clustertools sidecar, and the HTTP
 * gateway in front of them (see {@link SnapshotClusterHarness#startGatewayClusterTools()}). All three
 * tests share one boot - each is independent and order-free, so the shared live cluster is safe.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GatewayClusterToolsTest {

    /** How long to wait for a gateway-triggered snapshot to show up in snapshot-info. */
    private static final Duration SNAPSHOT_VISIBLE_TIMEOUT = Duration.ofMinutes(2);

    private LiveGatewayCluster cluster;
    private SnapshotHttp gateway;

    @BeforeAll
    void startCluster() throws Exception {
        cluster = SnapshotClusterHarness.startGatewayClusterTools();
        gateway = cluster.gateway();
    }

    @AfterAll
    void stopCluster() {
        if (cluster != null) {
            cluster.close();
        }
    }

    @Test
    @DisplayName("GET /api/v1/aeron-counters aggregates the single node's driver counters through the gateway")
    void aeronCountersFanOutReturnsPerNodeDriverCounters() {
        // Arrange - the live cluster (node + sidecar + gateway) is already up and seeded.

        // Act - ask the gateway to aggregate every node's Aeron media driver counters.
        GatewayResponse response = gateway.gatewayAeronCounters();

        // Assert - the gateway reports its clustered mode, the single known node, and that node's
        // counters scraped successfully from the co-located sidecar.
        assertEquals(200, response.status(), "aeron-counters should return 200: " + response.body());
        JSONObject body = response.body();
        assertEquals("CLUSTERED", body.getString("mode"), "gateway is running in clustered mode");
        assertEquals(1, body.getInt("nodeCount"), "the harness configures exactly one node");

        var nodes = body.getJSONArray("nodes");
        assertEquals(1, nodes.length(), "one node entry expected");
        JSONObject node = nodes.getJSONObject(0);
        assertFalse(node.getString("host").isBlank(), "node host should be populated");
        assertTrue(node.getBoolean("reachable"),
                "the co-located sidecar should be reachable: " + node);
        assertFalse(node.isNull("counters"),
                "reachable node must carry driver counters: " + node);
    }

    @Test
    @DisplayName("GET /api/v1/snapshot-info relays a snapshot taken through the gateway")
    void snapshotInfoFanOutReflectsGatewayTriggeredSnapshot() {
        // Arrange - take a cluster snapshot through the gateway so there is a snapshot to report.
        gateway.triggerSnapshot();

        // Act - poll the gateway's snapshot-info relay until the snapshot becomes visible.
        JSONObject info = awaitSnapshotPresent();

        // Assert - the relayed snapshot info reports a present, counted snapshot with a real log
        // position (proving the gateway fanned out to the sidecar and surfaced its reading).
        assertNotNull(info, "snapshot never became visible via the gateway within " + SNAPSHOT_VISIBLE_TIMEOUT);
        assertTrue(info.getBoolean("snapshotPresent"), "snapshot should be present: " + info);
        assertTrue(info.getInt("snapshotCount") >= 1,
                "at least one retained snapshot expected: " + info);
        assertTrue(info.getLong("logPosition") >= 0,
                "a valid snapshot has a non-negative log position: " + info);
    }

    @Test
    @DisplayName("POST /api/v1/snapshot-and-purge fans out and aggregates a per-node purge result")
    void snapshotAndPurgeFanOutAggregatesPerNodeResult() {
        // Arrange - the live cluster is seeded; the gateway will snapshot on the leader then purge.

        // Act - drive the gateway's cluster-wide snapshot-and-purge.
        GatewayResponse response = gateway.gatewaySnapshotAndPurge();

        // Assert - the aggregate reports success with one per-node purge result for the known node. A
        // light cluster has no history to reclaim, which the purger reports as a successful no-op, so
        // we assert on success rather than on bytes reclaimed.
        assertEquals(200, response.status(), "snapshot-and-purge should return 200: " + response.body());
        JSONObject body = response.body();
        assertTrue(body.getBoolean("success"),
                "snapshot and every node's purge should succeed: " + body);

        var nodes = body.getJSONArray("nodes");
        assertEquals(1, nodes.length(), "one per-node purge result expected: " + body);
        JSONObject node = nodes.getJSONObject(0);
        assertFalse(node.getString("host").isBlank(), "per-node result should name its host: " + node);
        assertTrue(node.getBoolean("success"), "the node's purge should succeed: " + node);

        // Assert - the purge did not corrupt live state: the seeded fixture is still served.
        try {
            gateway.verifyFixture(SnapshotFixture.VERSION);
        } catch (AssertionError e) {
            fail("cluster no longer serves the fixture after snapshot-and-purge: " + e.getMessage());
        }
    }

    private JSONObject awaitSnapshotPresent() {
        long deadline = System.nanoTime() + SNAPSHOT_VISIBLE_TIMEOUT.toNanos();
        JSONObject last = null;
        while (System.nanoTime() < deadline) {
            GatewayResponse response = gateway.gatewaySnapshotInfo();
            if (response.status() == 200) {
                last = response.body();
                if (last.optBoolean("snapshotPresent", false)) {
                    return last;
                }
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return last;
            }
        }
        return last;
    }
}
