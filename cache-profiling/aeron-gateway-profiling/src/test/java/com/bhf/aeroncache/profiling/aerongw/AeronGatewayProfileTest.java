package com.bhf.aeroncache.profiling.aerongw;

import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.backend.Backend;
import com.bhf.aeroncache.profiling.backend.Backends;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.gateway.GatewayLauncher;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.FanoutSpec;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Orchestrates an isolated CPU+allocation profile of the Aeron transport gateway. The gateway speaks SBE over
 * Aeron (not TCP) and is its own cluster client, so load is driven directly by a binary {@link GatewayClient}
 * (no separate mutation gateway). The gateway runs as a separate child JVM profiled by async-profiler; the
 * 1-node cluster or ephemeral cache ({@code -Pprofile.backend}), the shared external media driver and the binary
 * load driver all run in this (unprofiled) orchestrator, so only the gateway's own work appears in the JFR.
 * <p>
 * The gateway's HTTP health server (port 7073) is used only for process liveness; the real readiness barrier is
 * the load driver's binary client reporting connected over the Aeron request/response channels.
 */
@DisplayName("Aeron transport gateway profiling")
class AeronGatewayProfileTest {

    private static final Logger log = LogManager.getLogger(AeronGatewayProfileTest.class);

    private static final String GATEWAY_MAIN = "com.bhf.aeroncache.gateway.application.GatewayApplication";
    private static final int GATEWAY_HEALTH_PORT = 7073;
    private static final long GATEWAY_READY_TIMEOUT_MILLIS = 120_000;
    private static final long CLIENT_CONNECT_TIMEOUT_SECONDS = 120;
    private static final long CACHE_CREATE_TIMEOUT_SECONDS = 30;
    private static final long SUBSCRIBE_TIMEOUT_SECONDS = 60;

    @Test
    void profileAeronGateway() throws Exception {
        var scenario = ProfileScenario.read("aeron");
        var backendName = scenario.backend();
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        // How many independent binary clients drive the load. They share the gateway's request/response endpoints
        // (Aeron control-mode=response) but each has its own publication, response subscription and agent thread.
        // The aggregate request rate above is split across them (not multiplied), so this isolates the cost of
        // client/connection count at a fixed total load. Default 1 keeps the historical single-client behaviour.
        var clientCount = ProfileProps.intProp("profile.clientCount", 1);

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so the shared external media driver, the "
                + "gateway and the binary load driver agree on a directory");

        var jfr = Path.of("build", "reports", "profiling", "aeron-gateway-" + backendName + ".jfr").toAbsolutePath();
        var profiler = new AsyncProfilerControl(asprof, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        Backend backend = null;
        JavaProcess gateway = null;
        AeronGatewayLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            backend = Backends.create(backendName, "profile_aeron_gateway");
            backend.start();

            var gatewayEnv = new HashMap<>(backend.gatewayEnv());
            gatewayEnv.put("AERON_DIR", aeronDir);
            gatewayEnv.put("LAUNCH_EMBEDDED", "false");
            gatewayEnv.put("NEAR_CACHE_ENABLED", scenario.nearCacheEnv());
            // Pin the ingress endpoints so the binary load driver (localhost:7075 / localhost:7076) and the
            // gateway agree regardless of the runner's hostname resolution.
            gatewayEnv.put("GATEWAY_REQUEST_ENDPOINT", "0.0.0.0:7075");
            gatewayEnv.put("GATEWAY_RESPONSE_CONTROL_ENDPOINT", "localhost:7076");
            gateway = GatewayLauncher.launch(GATEWAY_MAIN, GATEWAY_HEALTH_PORT, gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            driver = new AeronGatewayLoadDriver().connect(aeronDir, CLIENT_CONNECT_TIMEOUT_SECONDS, clientCount);
            var fanout = scenario.workload() == Workload.STREAM_FANOUT ? FanoutSpec.read(scenario) : null;
            if (fanout != null) {
                driver.setupCaches(scenario.cacheCount(), CACHE_CREATE_TIMEOUT_SECONDS, fanout.counters());
                driver.subscribeAll(scenario.cacheCount(), fanout, SUBSCRIBE_TIMEOUT_SECONDS);
            } else {
                if (scenario.workload().usesKeyValueCaches()) {
                    driver.setupCaches(scenario.cacheCount(), CACHE_CREATE_TIMEOUT_SECONDS, false);
                }
                if (scenario.workload().usesCounterCaches()) {
                    driver.setupCaches(scenario.cacheCount(), CACHE_CREATE_TIMEOUT_SECONDS, true);
                }
            }
            log.info("Driving aeron {} load with {} client(s), near cache {}", scenario.workload(), clientCount,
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
                driver.tally().assertHealthy("aeron " + scenario.workload(), "SUCCESS");
            }
            if (fanout != null) {
                var silent = driver.silentSubscriptions(scenario.cacheCount());
                assertTrue(silent.isEmpty(), () -> "Subscribed caches received no streaming updates (fan-out broken), "
                        + "as client/cache: " + silent);
                log.info("Fan-out healthy: {} streaming updates across {} caches x {} clients",
                        driver.totalStreamUpdates(), scenario.cacheCount(), clientCount);
            }

            new ProfileReport("aeron-gateway", backendName, scenario.warmupSeconds(), scenario.durationSeconds(),
                    gateway.pid(), jfr.toString(), scenario.params(Map.of("clientCount", clientCount)))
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

    private static void drive(AeronGatewayLoadDriver driver, ProfileScenario scenario, long seconds) {
        switch (scenario.workload()) {
            case KV_POINT -> driver.drive(seconds, scenario.cacheCount(), scenario.keySpace(),
                    scenario.valueSizeBytes(), scenario.ratePerSecond(), scenario.readRatio());
            // Key-value fan-out is write-only, so every request fans out; counter fan-out increments via the schedule.
            case STREAM_FANOUT -> {
                if (FanoutSpec.read(scenario).counters()) {
                    driver.driveSchedule(seconds, scenario);
                } else {
                    driver.drive(seconds, scenario.cacheCount(), scenario.keySpace(), scenario.valueSizeBytes(),
                            scenario.ratePerSecond(), 0.0);
                }
            }
            case KV_WRITES, TTL, COUNTERS, COUNTER_POINT, COUNTER_TTL, RANGE_READS, HASH, ADMIN_READS, BULK, SUB_SNAPSHOT, SUB_CHURN, CACHE_LIFECYCLE -> driver.driveSchedule(seconds, scenario);
            default -> throw new IllegalStateException("No aeron driver for workload " + scenario.workload());
        }
    }
}
