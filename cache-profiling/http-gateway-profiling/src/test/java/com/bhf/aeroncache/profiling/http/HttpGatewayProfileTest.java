package com.bhf.aeroncache.profiling.http;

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
 * Orchestrates an isolated CPU+allocation profile of the HTTP gateway. Like the bidi websocket gateway the HTTP
 * gateway is its own cluster client, so load is driven directly against it (no separate SBE mutation gateway).
 * The gateway runs as a separate child JVM profiled by async-profiler; the 1-node cluster or ephemeral cache
 * ({@code -Pprofile.backend}), the shared external media driver and the lean HTTP load driver all run in this
 * (unprofiled) orchestrator, so only the gateway's own work appears in the JFR.
 */
@DisplayName("HTTP gateway profiling")
class HttpGatewayProfileTest {

    private static final Logger log = LogManager.getLogger(HttpGatewayProfileTest.class);

    private static final String GATEWAY_MAIN = "com.bhf.aeroncache.http.application.HttpApplication";
    private static final int GATEWAY_PORT = 7070;
    private static final long GATEWAY_READY_TIMEOUT_MILLIS = 120_000;
    private static final long WARMUP_READY_TIMEOUT_SECONDS = 120;

    @Test
    void profileHttpGateway() throws Exception {
        var scenario = ProfileScenario.read("http");
        var backendName = scenario.backend();
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        // How many independent client connections drive the load. The aggregate request rate above is split
        // evenly across them (not multiplied), so this isolates the cost of client/connection count at a fixed
        // total load. Default 1 keeps the historical single-client behaviour.
        var clientCount = ProfileProps.intProp("profile.clientCount", 1);

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so the shared external media driver and the "
                + "gateway agree on a directory");

        var jfr = Path.of("build", "reports", "profiling", "http-" + backendName + ".jfr").toAbsolutePath();
        var profiler = new AsyncProfilerControl(asprof, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        Backend backend = null;
        JavaProcess gateway = null;
        HttpLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            backend = Backends.create(backendName, "profile_http");
            backend.start();

            var gatewayEnv = new HashMap<>(backend.gatewayEnv());
            gatewayEnv.put("AERON_DIR", aeronDir);
            gatewayEnv.put("LAUNCH_EMBEDDED", "false");
            gatewayEnv.put("NEAR_CACHE_ENABLED", scenario.nearCacheEnv());
            gateway = GatewayLauncher.launch(GATEWAY_MAIN, GATEWAY_PORT, gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            driver = new HttpLoadDriver().connect("http://localhost:" + GATEWAY_PORT, clientCount);
            driver.warmUp(WARMUP_READY_TIMEOUT_SECONDS);
            if (scenario.workload().usesKeyValueCaches()) {
                driver.setupCaches(scenario.cacheCount(), false);
            }
            if (scenario.workload().usesCounterCaches()) {
                driver.setupCaches(scenario.cacheCount(), true);
            }
            log.info("Driving HTTP {} load with {} client(s), near cache {}", scenario.workload(), clientCount,
                    scenario.nearCache());

            // Warm the JIT and near cache before the capture window so the profile reflects steady state.
            drive(driver, scenario, scenario.warmupSeconds());

            profiler.start(gateway.pid(), jfr);
            driver.tally().start();
            drive(driver, scenario, scenario.durationSeconds());
            profiler.stop(gateway.pid());
            driver.tally().stop();
            driver.drainSchedule();
            if (scenario.expectsAllSuccess()) {
                driver.tally().assertHealthy("http " + scenario.workload(), "200");
            }

            new ProfileReport("http", backendName, scenario.warmupSeconds(), scenario.durationSeconds(), gateway.pid(),
                    jfr.toString(), scenario.params(Map.of("clientCount", clientCount)))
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

    private static void drive(HttpLoadDriver driver, ProfileScenario scenario, long seconds) {
        switch (scenario.workload()) {
            case KV_POINT -> driver.drive(seconds, scenario.cacheCount(), scenario.keySpace(),
                    scenario.valueSizeBytes(), scenario.ratePerSecond(), scenario.readRatio());
            case KV_WRITES, TTL, COUNTERS, COUNTER_POINT, COUNTER_TTL, RANGE_READS, HASH, ADMIN_READS, BULK, CACHE_LIFECYCLE -> driver.driveSchedule(seconds, scenario);
            default -> throw new IllegalStateException("No HTTP driver for workload " + scenario.workload());
        }
    }
}
