package com.bhf.aeroncache.profiling.bidi;

import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.backend.Backend;
import com.bhf.aeroncache.profiling.backend.Backends;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.gateway.GatewayLauncher;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.ProfileProps;
import com.bhf.aeroncache.profiling.ProfileReport;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Orchestrates an isolated CPU+allocation profile of the bidirectional websocket gateway. The gateway runs as
 * a separate child JVM profiled by async-profiler; the 1-node cluster or ephemeral cache ({@code -Pprofile.backend}),
 * the shared external media driver and the lean load driver all run in this (unprofiled) orchestrator, so only
 * the gateway's own work appears in the JFR.
 */
@DisplayName("Bidi websocket gateway profiling")
class BidiWsGatewayProfileTest {

    private static final Logger log = LogManager.getLogger(BidiWsGatewayProfileTest.class);

    private static final String GATEWAY_MAIN = "com.bhf.aeroncache.ws.application.WebsocketApplication";
    private static final int GATEWAY_PORT = 7071;
    private static final String BIDI_PATH = "/api/ws/v1/bidi";
    private static final long GATEWAY_READY_TIMEOUT_MILLIS = 120_000;
    private static final long WARMUP_READY_TIMEOUT_SECONDS = 120;

    @Test
    void profileBidiWsGateway() throws Exception {
        var durationSeconds = ProfileProps.longProp("profile.durationSeconds", 120);
        var warmupSeconds = ProfileProps.longProp("profile.warmupSeconds", 30);
        var backendName = ProfileProps.str("profile.backend", "clustered");
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        var cacheCount = ProfileProps.intProp("profile.cacheCount", 8);
        var keySpace = ProfileProps.intProp("profile.keySpace", 256);
        var valueSizeBytes = ProfileProps.intProp("profile.valueSizeBytes", 0);
        var mutationsPerSecond = ProfileProps.intProp("profile.mutationsPerSecond", 2000);
        // Mirror the gateway's runtime default (dsl-json); pass -Pprofile.bidiJsonImpl=jackson to profile the
        // original streaming-Jackson path for the A/B comparison.
        var bidiJsonImpl = ProfileProps.str("profile.bidiJsonImpl", "dsljson");

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so the shared external media driver and the "
                + "gateway agree on a directory");

        var jfr = Path.of("build", "reports", "profiling", "bidi-ws-" + backendName + "-" + bidiJsonImpl + ".jfr")
                .toAbsolutePath();
        var profiler = new AsyncProfilerControl(asprof, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        Backend backend = null;
        JavaProcess gateway = null;
        BidiLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            backend = Backends.create(backendName, "profile_bidi_ws");
            backend.start();

            var gatewayEnv = new HashMap<>(backend.gatewayEnv());
            gatewayEnv.put("AERON_DIR", aeronDir);
            gatewayEnv.put("LAUNCH_EMBEDDED", "false");
            gatewayEnv.put("NEAR_CACHE_ENABLED", "true");
            // Select the gateway's bidi JSON codec (jackson | dsljson) for the allocation A/B.
            gatewayEnv.put("BIDI_JSON_IMPL", bidiJsonImpl);
            log.info("Profiling bidi-ws gateway with BIDI_JSON_IMPL={}", bidiJsonImpl);
            gateway = GatewayLauncher.launch(GATEWAY_MAIN, GATEWAY_PORT, gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            driver = new BidiLoadDriver().connect("ws://localhost:" + GATEWAY_PORT + BIDI_PATH);
            driver.warmUp(WARMUP_READY_TIMEOUT_SECONDS);
            driver.setupCaches(cacheCount);

            // Warm the JIT and near cache before the capture window so the profile reflects steady state.
            driver.drive(warmupSeconds, cacheCount, keySpace, valueSizeBytes, mutationsPerSecond);

            profiler.start(gateway.pid(), jfr);
            driver.drive(durationSeconds, cacheCount, keySpace, valueSizeBytes, mutationsPerSecond);
            profiler.stop(gateway.pid());

            new ProfileReport("bidi-ws", backendName, warmupSeconds, durationSeconds, gateway.pid(), jfr.toString(),
                    java.util.Map.of("bidiJsonImpl", bidiJsonImpl))
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            CloseHelper.quietClose(driver);
            if (gateway != null) {
                gateway.close();
            }
            CloseHelper.quietClose(backend);
            // Driver is left for JVM shutdown to reclaim (dirDeleteOnShutdown); closing it here races
            // still-live Aeron client conductors, whose default error handler calls System.exit(255).
        }
    }
}
