package com.bhf.aeroncache.profiling.bidi;

import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.backend.Backend;
import com.bhf.aeroncache.profiling.backend.Backends;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.gateway.GatewayLauncher;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.ProfileProps;
import com.bhf.aeroncache.profiling.ProfileReport;
import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.Workload;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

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
        var scenario = ProfileScenario.read("bidi-ws");
        var backendName = scenario.backend();
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        // How many independent bidi websocket clients drive the load. Each subscribes to every cache and shares
        // the write load, so the aggregate write rate above is split across them (not multiplied) while every
        // write fans out to all N connections. Default 1 keeps the historical single-client behaviour.
        var clientCount = ProfileProps.intProp("profile.clientCount", 1);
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
            gatewayEnv.put("NEAR_CACHE_ENABLED", scenario.nearCacheEnv());
            // Select the gateway's bidi JSON codec (jackson | dsljson) for the allocation A/B.
            gatewayEnv.put("BIDI_JSON_IMPL", bidiJsonImpl);
            log.info("Profiling bidi-ws gateway with BIDI_JSON_IMPL={}", bidiJsonImpl);
            gateway = GatewayLauncher.launch(GATEWAY_MAIN, GATEWAY_PORT, gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            driver = new BidiLoadDriver().connect("ws://localhost:" + GATEWAY_PORT + BIDI_PATH, clientCount);
            driver.warmUp(WARMUP_READY_TIMEOUT_SECONDS);
            if (scenario.workload() == Workload.STREAM_FANOUT) {
                var fanout = FanoutSpec.read(scenario);
                driver.setupCaches(scenario.cacheCount(), fanout, fanout.counters());
            } else {
                if (scenario.workload().usesKeyValueCaches()) {
                    driver.setupCaches(scenario.cacheCount(), null, false);
                }
                if (scenario.workload().usesCounterCaches()) {
                    driver.setupCaches(scenario.cacheCount(), null, true);
                }
            }
            log.info("Driving bidi-ws {} load with {} client(s), near cache {}", scenario.workload(), clientCount,
                    scenario.nearCache());

            // Warm the JIT and near cache before the capture window so the profile reflects steady state.
            long warmupWrites = drive(driver, scenario, scenario.warmupSeconds());

            profiler.start(gateway.pid(), jfr);
            driver.tally().start();
            long captureWrites = drive(driver, scenario, scenario.durationSeconds());
            profiler.stop(gateway.pid());
            driver.tally().stop();
            driver.drainSchedule();

            if (scenario.workload() == Workload.STREAM_FANOUT) {
                driver.assertFanOutHealthy(warmupWrites + captureWrites);
            }
            if (scenario.expectsAllSuccess()) {
                driver.tally().assertHealthy("bidi-ws " + scenario.workload(), "SUCCESS");
            }

            new ProfileReport("bidi-ws", backendName, scenario.warmupSeconds(), scenario.durationSeconds(), gateway.pid(),
                    jfr.toString(), scenario.params(Map.of("bidiJsonImpl", bidiJsonImpl, "clientCount", clientCount)))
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

    /** Drive one window of the scenario's workload; returns the writes issued. */
    private static long drive(BidiLoadDriver driver, ProfileScenario scenario, long seconds) {
        return switch (scenario.workload()) {
            // Counter fan-out drives increments through the schedule; key-value fan-out drives plain writes.
            case STREAM_FANOUT -> FanoutSpec.read(scenario).counters()
                    ? driver.driveSchedule(seconds, scenario)
                    : driver.drive(seconds, scenario.cacheCount(), scenario.keySpace(), scenario.valueSizeBytes(),
                    scenario.ratePerSecond());
            case KV_POINT, KV_WRITES, TTL, COUNTERS, COUNTER_POINT, COUNTER_TTL, RANGE_READS, HASH, ADMIN_READS, BULK, SUB_SNAPSHOT, SUB_CHURN, CACHE_LIFECYCLE -> driver.driveSchedule(seconds, scenario);
            default -> throw new IllegalStateException("No bidi-ws driver for workload " + scenario.workload());
        };
    }
}
