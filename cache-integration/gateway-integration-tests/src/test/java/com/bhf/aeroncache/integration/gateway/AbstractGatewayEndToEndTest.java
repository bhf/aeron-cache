package com.bhf.aeroncache.integration.gateway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;

/**
 * Shared full-stack embedded end-to-end test harness for the Aeron gateway.
 * <p>
 * Concrete subclasses supply the backend the gateway runs against by implementing
 * {@link #startBackend()} (a real in-process RAFT cluster, or a single in-process ephemeral cache) and
 * naming it via {@link #expectedBackendMode()}. Everything downstream of that — the dedicated client media
 * driver, the client, the {@link RecordingListener} used for assertions, and the connection warm-up — is
 * owned by the shared {@link GatewayClientHarness}, so both deployments exercise the identical production
 * path: client request encoding, gateway ingress decode, backend round-trip, and the batch/end-of-batch
 * streaming responses over real Aeron response channels.
 * <p>
 * The end-to-end {@link org.junit.jupiter.api.Test}s themselves live in the per-concern test-interface
 * mixins this class implements — {@link GatewayCrudTests}, {@link GatewaySubscriptionTests},
 * {@link GatewayCounterTests}, {@link GatewayTimerTests}, {@link GatewayBulkTests} and
 * {@link GatewayInfoTests} — each reaching the live harness through {@link #harness()}. The full suite runs
 * identically against every concrete backend.
 * <p>
 * The gateway binds {@code localhost:7075} (request) and {@code localhost:7076} (response control) as
 * configured by each module's {@code src/test/resources/test.env}, so the in-process client can reach it
 * deterministically.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractGatewayEndToEndTest implements
        GatewayCrudTests,
        GatewaySubscriptionTests,
        GatewayCounterTests,
        GatewayTimerTests,
        GatewayBulkTests,
        GatewayInfoTests {

    private final GatewayClientHarness harness = new GatewayClientHarness();

    @Override
    public GatewayClientHarness harness() {
        return harness;
    }

    /**
     * Starts the backend the gateway will front (cluster or ephemeral cache) and the
     * {@link com.bhf.aeroncache.gateway.application.GatewayApplication} itself. Called once, before the
     * shared client harness is stood up.
     */
    protected abstract void startBackend() throws Exception;

    @BeforeAll
    void startBackendAndClient() throws Exception {
        startBackend();
        harness.start();
    }

    @AfterAll
    void stopClient() {
        harness.stop();
        // The in-process backend and gateway are torn down when the (forked) test JVM exits.
    }
}
