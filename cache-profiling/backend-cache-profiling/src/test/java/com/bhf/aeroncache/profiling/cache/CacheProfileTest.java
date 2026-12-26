package com.bhf.aeroncache.profiling.cache;

import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.backend.CacheLauncher;
import com.bhf.aeroncache.profiling.load.CacheGatewayLoadDriver;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.ProfileProps;
import com.bhf.aeroncache.profiling.ProfileReport;
import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.Workload;
import com.bhf.aeroncache.profiling.ProfiledCacheBackend;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Orchestrates an isolated CPU+allocation profile of the backend cache (a 1-node RAFT cluster node or an
 * ephemeral cache, selected by {@code -Pprofile.backend}). This is the inverse of the gateway profiles: here
 * the cache is the thing being profiled, so it runs as a separate child JVM that async-profiler attaches to,
 * while the aeron transport gateway that drives it, the shared external media driver and the binary load driver
 * all run in this (unprofiled) orchestrator JVM. Only the cache's own request handling - ingress decode, map
 * apply, subscription fan-out and egress - lands in the JFR.
 * <p>
 * Load is driven exactly as the soaks drive it: a binary {@link com.bhf.aeroncache.gateway.client.application.GatewayClient}
 * sends a steady read/write mix over Aeron to an in-orchestrator {@link com.bhf.aeroncache.gateway.application.GatewayApplication},
 * which forwards it to the cache child. The gateway's near cache is off so every read and write reaches the
 * cache. The real readiness barrier is the gateway reporting the backend connected and the load driver's caches
 * being created; the cache child exposes no HTTP port of its own.
 * <p>
 * {@code -Pprofile.subscriptionMode} selects what is profiled: {@code NONE} (default) drives the read/write
 * command mix above; {@code FULL} or {@code PATCH} opens one whole-cache subscription per cache in that mode
 * and drives write-only load, so the capture reflects the backend's subscription fan-out - and, for
 * {@code PATCH}, the per-mutation merge-patch compute on the cluster thread. Because the Aeron gateway collapses
 * to a single backend cluster session, one subscription per cache is all the backend sees; the run asserts
 * every subscribed cache received updates so a broken fan-out fails the profile rather than silently measuring
 * nothing.
 */
@DisplayName("Backend cache profiling")
class CacheProfileTest {

    private static final Logger log = LogManager.getLogger(CacheProfileTest.class);

    private static final long GATEWAY_READY_TIMEOUT_SECONDS = 120;
    private static final long CACHE_CREATE_TIMEOUT_SECONDS = 60;
    private static final long SUBSCRIBE_TIMEOUT_SECONDS = 60;
    private static final long TTL_VERIFY_TIMEOUT_SECONDS = 60;

    @Test
    void profileBackendCache() throws Exception {
        // Legacy knob from the Cache Profiling workflow: NONE drives the read/write command mix; FULL/PATCH opens
        // one whole-cache subscription per cache in that mode and drives write-only load so the backend's
        // subscription fan-out (and, for PATCH, the merge-patch compute) is what the profile captures. With no
        // explicit profile.workload it picks the preset; under STREAM_FANOUT it picks the subscription mode.
        var requestedMode = ProfileProps.str("profile.subscriptionMode", "NONE").toUpperCase();
        var scenario = ProfileScenario.read("cache",
                "NONE".equals(requestedMode) ? Workload.KV_POINT : Workload.STREAM_FANOUT);
        var fanout = scenario.workload() == Workload.STREAM_FANOUT ? FanoutSpec.read(scenario) : null;
        // Counter fan-out drives increments through the schedule; key-value fan-out drives write-only load.
        var counterFanout = fanout != null && fanout.counters();
        var subscriptionMode = fanout != null ? fanout.modeName() : "NONE";
        var backendName = scenario.backend();
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var cacheHeap = ProfileProps.str("profile.cacheMaxHeap", "1g");
        var cacheCount = scenario.cacheCount();
        var keySpace = scenario.keySpace();
        var valueSizeBytes = scenario.valueSizeBytes();
        var requestsPerSecond = scenario.ratePerSecond();
        var readRatio = scenario.readRatio();

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so the shared external media driver, the "
                + "gateway and the cache child agree on a directory");

        var backend = ProfiledCacheBackend.from(backendName);
        var dataDir = Path.of("build", "profile-cache-node").toAbsolutePath().toString();
        var jfr = Path.of("build", "reports", "profiling", "cache-" + backend.label() + ".jfr").toAbsolutePath();
        var profiler = new AsyncProfilerControl(asprof, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        JavaProcess cache = null;
        CacheGatewayLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            // The cache under profile: forked first so it is listening before the gateway attempts to connect
            // (the clustered node also needs time to form its single-node cluster).
            cache = CacheLauncher.launch(ProfiledCacheBackend.CACHE_MAIN, backend.childEnv(aeronDir, dataDir), cacheHeap);

            driver = new CacheGatewayLoadDriver().start(aeronDir, backend.clustered(), GATEWAY_READY_TIMEOUT_SECONDS);
            if (scenario.workload().usesKeyValueCaches() && !counterFanout) {
                driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS, false);
            }
            if (scenario.workload().usesCounterCaches() || counterFanout) {
                driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS, true);
            }

            var subscribing = fanout != null;
            if (subscribing) {
                driver.subscribeAll(cacheCount, fanout, SUBSCRIBE_TIMEOUT_SECONDS);
                // Write-driven under subscription load: force all writes so every mutation fans out.
                readRatio = 0.0;
                log.info("Subscription profiling enabled ({} {}): driving {} for fan-out", fanout.counters() ? "counters" : "caches",
                        subscriptionMode, counterFanout ? "counter increments" : "write-only load");
            }

            // Warm the JIT and backend before the capture window so the profile reflects steady state.
            var scheduled = switch (scenario.workload()) {
                case KV_WRITES, TTL, COUNTERS, COUNTER_POINT, COUNTER_TTL, RANGE_READS, HASH, ADMIN_READS, BULK, SUB_SNAPSHOT, SUB_CHURN, CACHE_LIFECYCLE -> true;
                case STREAM_FANOUT -> counterFanout;
                default -> false;
            };
            if (scheduled) {
                driver.driveSchedule(scenario.warmupSeconds(), scenario);
            } else {
                driver.drive(scenario.warmupSeconds(), cacheCount, keySpace, valueSizeBytes, requestsPerSecond, readRatio);
            }

            profiler.start(cache.pid(), jfr);
            if (scheduled) {
                driver.tally().start();
                driver.driveSchedule(scenario.durationSeconds(), scenario);
            } else {
                driver.drive(scenario.durationSeconds(), cacheCount, keySpace, valueSizeBytes, requestsPerSecond, readRatio);
            }
            profiler.stop(cache.pid());
            if (scheduled) {
                driver.tally().stop();
                driver.drainSchedule();
                if (scenario.expectsAllSuccess()) {
                    driver.tally().assertHealthy("cache " + scenario.workload(), "SUCCESS");
                }
                if (scenario.workload().usesTtl()) {
                    driver.verifyTtlExpiry(scenario, TTL_VERIFY_TIMEOUT_SECONDS);
                }
            }

            if (subscribing) {
                var silent = driver.silentCaches(cacheCount);
                assertTrue(silent.isEmpty(), () -> "Subscribed caches received no streaming updates (fan-out broken): " + silent);
                log.info("Subscription fan-out healthy: {} streaming updates across {} caches",
                        driver.totalStreamUpdates(), cacheCount);
            }

            new ProfileReport("backend-cache", backend.label(), scenario.warmupSeconds(), scenario.durationSeconds(),
                    cache.pid(), jfr.toString(), scenario.params(Map.of("subscriptionMode", subscriptionMode)))
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            CloseHelper.quietClose(driver);
            if (cache != null) {
                cache.close();
            }
            // Driver is left for JVM shutdown to reclaim (dirDeleteOnShutdown), as in the gateway profiles: closing
            // it here races the in-orchestrator gateway's still-live Aeron client conductors, whose default error
            // handler calls System.exit(255) and fails an otherwise passed run.
        }
    }
}
