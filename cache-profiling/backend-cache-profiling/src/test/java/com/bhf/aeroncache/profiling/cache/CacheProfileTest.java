package com.bhf.aeroncache.profiling.cache;

import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.backend.CacheLauncher;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.ProfileProps;
import com.bhf.aeroncache.profiling.ProfileReport;
import com.bhf.aeroncache.profiling.ProfiledCacheBackend;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;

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
 */
@DisplayName("Backend cache profiling")
class CacheProfileTest {

    private static final Logger log = LogManager.getLogger(CacheProfileTest.class);

    private static final long GATEWAY_READY_TIMEOUT_SECONDS = 120;
    private static final long CACHE_CREATE_TIMEOUT_SECONDS = 60;

    @Test
    void profileBackendCache() throws Exception {
        var durationSeconds = ProfileProps.longProp("profile.durationSeconds", 120);
        var warmupSeconds = ProfileProps.longProp("profile.warmupSeconds", 30);
        var backendName = ProfileProps.str("profile.backend", "clustered");
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var cacheHeap = ProfileProps.str("profile.cacheMaxHeap", "1g");
        var cacheCount = ProfileProps.intProp("profile.cacheCount", 8);
        var keySpace = ProfileProps.intProp("profile.keySpace", 256);
        var valueSizeBytes = ProfileProps.intProp("profile.valueSizeBytes", 0);
        var requestsPerSecond = ProfileProps.intProp("profile.mutationsPerSecond", 2000);
        var readRatio = ProfileProps.doubleProp("profile.readRatio", 0.5);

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
            driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS);

            // Warm the JIT and backend before the capture window so the profile reflects steady state.
            driver.drive(warmupSeconds, cacheCount, keySpace, valueSizeBytes, requestsPerSecond, readRatio);

            profiler.start(cache.pid(), jfr);
            driver.drive(durationSeconds, cacheCount, keySpace, valueSizeBytes, requestsPerSecond, readRatio);
            profiler.stop(cache.pid());

            new ProfileReport("backend-cache", backend.label(), warmupSeconds, durationSeconds, cache.pid(), jfr.toString())
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            CloseHelper.quietClose(driver);
            if (cache != null) {
                cache.close();
            }
            CloseHelper.quietClose(mediaDriver);
        }
    }
}
