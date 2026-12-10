package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.application.ClusterLauncher;
import com.bhf.aeroncache.gateway.application.GatewayApplication;
import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Multi-client end-to-end test for the Aeron gateway, focused on <em>response isolation</em>.
 * <p>
 * Several independent {@link GatewayClient}s — each a {@link GatewayClientHarness} on its own media driver,
 * mirroring separate client processes — connect concurrently to a single real {@link GatewayApplication} in
 * front of a real in-process RAFT cluster. All clients share the gateway's request/response endpoints; the
 * gateway distinguishes them by the request {@link io.aeron.Image} {@code correlationId()} and routes each
 * response over that session's own Aeron response channel ({@code control-mode=response}).
 * <p>
 * The tests assert that a client only ever observes callbacks for the requests <em>it</em> issued (command
 * responses, batched entries) and that streaming updates reach only subscribed clients — i.e. there is no
 * cross-talk between sessions.
 */
@DisplayName("Gateway multi-client response isolation")
class GatewayMultiClientIsolationTest {

    private static final int CLUSTER_NODES = 3;
    private static final long TTL_NONE = GatewayClientHarness.TTL_NONE;

    private static final List<GatewayClientHarness> clients = new ArrayList<>();
    private static GatewayClientHarness clientA;
    private static GatewayClientHarness clientB;
    private static GatewayClientHarness clientC;

    @BeforeAll
    static void startBackendAndClients() throws Exception {
        // Real 3-node RAFT cluster and the real gateway server edge, all in this JVM.
        ClusterLauncher.launchTestCluster(CLUSTER_NODES, "gateway_multiclient");
        GatewayApplication.start(0);

        // Three fully independent clients, each with its own media driver (as separate processes would be).
        clientA = connect("A");
        clientB = connect("B");
        clientC = connect("C");
        clients.add(clientA);
        clients.add(clientB);
        clients.add(clientC);
    }

    @AfterAll
    static void stopClients() {
        clients.forEach(GatewayClientHarness::stop);
        clients.clear();
        // The in-process cluster and gateway are torn down when the (forked) test JVM exits.
    }

    @Test
    @DisplayName("Each client only receives command responses for the requests it sent")
    void shouldIsolateCommandResponsesPerClient() {
        // Arrange: give every client its own cache and its own pair of correlation ids.
        var caches = new HashMap<GatewayClientHarness, String>();
        var createCorr = new HashMap<GatewayClientHarness, String>();
        var addCorr = new HashMap<GatewayClientHarness, String>();
        for (GatewayClientHarness c : clients) {
            caches.put(c, uniqueCache("iso-" + c.name));
            createCorr.put(c, correlationId());
            addCorr.put(c, correlationId());
        }

        // Act: interleave the sends across all clients so responses race back concurrently.
        for (GatewayClientHarness c : clients) {
            c.client.createCache(createCorr.get(c), caches.get(c));
        }
        for (GatewayClientHarness c : clients) {
            c.awaitCommandSuccess(createCorr.get(c));
            c.client.addEntry(addCorr.get(c), caches.get(c), "k", "v", TTL_NONE);
        }
        for (GatewayClientHarness c : clients) {
            c.awaitCommandSuccess(addCorr.get(c));
        }

        // Assert: each client saw its own correlation ids and none belonging to another client.
        // Correlation ids are globally-unique UUIDs, so any foreign id in a client's callbacks is a routing leak.
        for (GatewayClientHarness c : clients) {
            Set<String> mine = Set.of(createCorr.get(c), addCorr.get(c));
            Set<String> seen = c.listener.commandResponses.keySet();
            assertTrue(seen.containsAll(mine), c.name + " is missing responses to its own requests");

            Set<String> foreign = new HashSet<>();
            for (GatewayClientHarness other : clients) {
                if (other != c) {
                    foreign.add(createCorr.get(other));
                    foreign.add(addCorr.get(other));
                }
            }
            assertTrue(Collections.disjoint(seen, foreign),
                    c.name + " received a command response meant for another client");
        }
    }

    @Test
    @DisplayName("Concurrent getEntries return each client only the contents of its own cache")
    void shouldIsolateGetEntriesPerClient() {
        // Arrange: distinct caches with distinct contents, one per client.
        var cacheA = uniqueCache("entries-A");
        var cacheB = uniqueCache("entries-B");
        var cacheC = uniqueCache("entries-C");
        var contentA = Map.of("a1", "va1", "a2", "va2");
        var contentB = Map.of("b1", "vb1");
        var contentC = Map.of("c1", "vc1", "c2", "vc2", "c3", "vc3");
        createAndFill(clientA, cacheA, contentA);
        createAndFill(clientB, cacheB, contentB);
        createAndFill(clientC, cacheC, contentC);

        // Act: each client reads its own cache concurrently, with its own correlation id.
        var getA = correlationId();
        var getB = correlationId();
        var getC = correlationId();
        clientA.client.getEntries(getA, cacheA);
        clientB.client.getEntries(getB, cacheB);
        clientC.client.getEntries(getC, cacheC);
        clientA.awaitEntries(getA);
        clientB.awaitEntries(getB);
        clientC.awaitEntries(getC);

        // Assert: each client got exactly its own cache's contents...
        assertEquals(contentA, clientA.listener.entriesAccumulated.get(getA));
        assertEquals(contentB, clientB.listener.entriesAccumulated.get(getB));
        assertEquals(contentC, clientC.listener.entriesAccumulated.get(getC));

        // ...and no client observed another client's getEntries correlation id.
        assertFalse(clientB.listener.entriesAccumulated.containsKey(getA), "B saw A's entries response");
        assertFalse(clientC.listener.entriesAccumulated.containsKey(getA), "C saw A's entries response");
        assertFalse(clientA.listener.entriesAccumulated.containsKey(getB), "A saw B's entries response");
        assertFalse(clientC.listener.entriesAccumulated.containsKey(getB), "C saw B's entries response");
        assertFalse(clientA.listener.entriesAccumulated.containsKey(getC), "A saw C's entries response");
        assertFalse(clientB.listener.entriesAccumulated.containsKey(getC), "B saw C's entries response");
    }

    @Test
    @DisplayName("Streaming updates are delivered only to the subscribed client")
    void shouldRouteStreamUpdatesToSubscribersOnly() {
        // Arrange: clientA creates a cache and subscribes to it; B and C do not subscribe.
        var cacheId = uniqueCache("stream");
        var createCorr = correlationId();
        clientA.client.createCache(createCorr, cacheId);
        clientA.awaitCommandSuccess(createCorr);

        var subCorr = correlationId();
        clientA.client.subscribe(subCorr, List.of(cacheId), false, false);
        // Ensure the gateway has processed clientA's subscribe before anyone writes. Frames on a single
        // client's publication are ordered, so a subsequent round-trip completing proves the subscribe
        // frame was already consumed by the ingress agent (which handles all sessions on one thread).
        var probeCorr = correlationId();
        clientA.client.getStats(probeCorr);
        clientA.awaitStats(probeCorr);

        // Act: a different, non-subscribed client (B) writes to the cache.
        var addCorr = correlationId();
        clientB.client.addEntry(addCorr, cacheId, "sk", "sv", TTL_NONE);
        clientB.awaitCommandSuccess(addCorr);

        // Assert: the subscriber (A) receives the ADD_ITEM update...
        await().atMost(30, SECONDS).until(() -> clientA.listener.streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("sk")));

        // ...and the non-subscribed clients never receive a streaming update for that cache.
        assertTrue(clientB.listener.streamUpdates.stream().noneMatch(u -> u.cacheId().equals(cacheId)),
                "non-subscribed client B received a streaming update");
        assertTrue(clientC.listener.streamUpdates.stream().noneMatch(u -> u.cacheId().equals(cacheId)),
                "non-subscribed client C received a streaming update");
    }

    private static GatewayClientHarness connect(String name) throws Exception {
        var harness = new GatewayClientHarness(name);
        harness.start();
        return harness;
    }

    private static void createAndFill(GatewayClientHarness c, String cacheId, Map<String, String> entries) {
        var createCorr = correlationId();
        c.client.createCache(createCorr, cacheId);
        c.awaitCommandSuccess(createCorr);
        entries.forEach((k, v) -> {
            var corr = correlationId();
            c.client.addEntry(corr, cacheId, k, v, TTL_NONE);
            c.awaitCommandSuccess(corr);
        });
    }

    private static String uniqueCache(String prefix) {
        return GatewayClientHarness.uniqueCache(prefix);
    }

    private static String correlationId() {
        return GatewayClientHarness.correlationId();
    }
}
