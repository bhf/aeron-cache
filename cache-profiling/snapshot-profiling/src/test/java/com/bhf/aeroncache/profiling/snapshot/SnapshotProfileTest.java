package com.bhf.aeroncache.profiling.snapshot;

import com.bhf.aeroncache.profiling.ProfileProps;
import com.bhf.aeroncache.profiling.ProfileReport;
import com.bhf.aeroncache.profiling.ProfiledCacheBackend;
import com.bhf.aeroncache.profiling.backend.CacheLauncher;
import com.bhf.aeroncache.profiling.load.CacheGatewayLoadDriver;
import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Isolated CPU+allocation profile of the clustered backend's snapshot paths. Like the backend-cache profile the
 * cache runs as a separate child JVM that async-profiler sees, while the aeron gateway that drives it, the
 * shared external media driver and the binary load driver all run in this (unprofiled) orchestrator; but here
 * the thing measured is not steady request handling, it is the snapshot machinery, which only runs when a
 * snapshot is taken or a node recovers. {@code -Pprofile.snapshotMode} selects which:
 *
 * <ul>
 *   <li>{@code TAKE} - seed {@code cacheCount x keySpace} entries, then (profiler attached) request snapshots
 *       in a loop for the capture window, each confirmed durable by the cluster recording log growing. The JFR
 *       is dominated by {@link com.bhf.aeroncache.services.cluster.AbstractCacheClusterService#onTakeSnapshot}
 *       on the service thread - timers plus {@code cacheManager.takeSnapshot} serializing every entry to the
 *       snapshot publication. Looping accumulates samples across many snapshots of the same state.</li>
 *   <li>{@code LOAD} - seed and snapshot the same state, stop the node (optionally seeding the recording log
 *       from the snapshot so recovery can only come from the snapshot, not log replay), then relaunch the node
 *       with async-profiler as a startup {@code -agentpath} agent so the cold {@code onStart -> loadSnapshot}
 *       recovery lands in the JFR. One recovery is profiled per run (it is a one-shot event), so the seeded
 *       state should be large enough to be measurable.</li>
 * </ul>
 *
 * <p>Snapshots are a clustered-only concept (an ephemeral cache has no RAFT log), so this profile rejects any
 * backend other than {@code clustered}.
 */
@DisplayName("Backend snapshot profiling")
class SnapshotProfileTest {

    private static final Logger log = LogManager.getLogger(SnapshotProfileTest.class);

    private static final long GATEWAY_READY_TIMEOUT_SECONDS = 120;
    private static final long CACHE_CREATE_TIMEOUT_SECONDS = 60;
    private static final long SEED_TIMEOUT_SECONDS = 180;
    private static final long RECOVERY_READY_TIMEOUT_SECONDS = 180;

    @Test
    void profileSnapshot() throws Exception {
        var backendName = ProfileProps.str("profile.backend", "clustered");
        assertTrue("clustered".equalsIgnoreCase(backendName),
                "snapshot profiling is clustered-only (an ephemeral cache has no snapshots); "
                        + "got profile.backend=" + backendName);

        var mode = ProfileProps.str("profile.snapshotMode", "TAKE").toUpperCase();
        var durationSeconds = ProfileProps.longProp("profile.durationSeconds", 120);
        var asprof = ProfileProps.str("profile.asprof", null);
        var asprofLib = ProfileProps.str("profile.asprofLib", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var cacheHeap = ProfileProps.str("profile.cacheMaxHeap", "1g");
        var cacheCount = ProfileProps.intProp("profile.cacheCount", 8);
        var keySpace = ProfileProps.intProp("profile.keySpace", 4096);
        var valueSizeBytes = ProfileProps.intProp("profile.valueSizeBytes", 256);
        var snapshotRounds = ProfileProps.intProp("profile.snapshotRounds", 0);
        var durabilityTimeout = ProfileProps.longProp("profile.snapshotDurabilityTimeoutSeconds", 120);

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so the shared external media driver, the "
                + "gateway and the cache child agree on a directory");

        var backend = ProfiledCacheBackend.from(backendName);
        var dataDir = Path.of("build", "profile-snapshot-node").toAbsolutePath().toString();
        var jfr = Path.of("build", "reports", "profiling",
                "snapshot-" + mode.toLowerCase() + ".jfr").toAbsolutePath();
        var trigger = new SnapshotTrigger(dataDir);

        if ("TAKE".equals(mode)) {
            profileTake(backend, aeronDir, dataDir, cacheHeap, cacheCount, keySpace, valueSizeBytes,
                    asprof, asprofLib, allocInterval, durationSeconds, snapshotRounds, durabilityTimeout,
                    jfr, trigger);
        } else if ("LOAD".equals(mode)) {
            var seedRecordingLog = ProfileProps.boolProp("profile.seedRecordingLogFromSnapshot", true);
            profileLoad(backend, aeronDir, dataDir, cacheHeap, cacheCount, keySpace, valueSizeBytes,
                    asprof, asprofLib, allocInterval, durabilityTimeout, seedRecordingLog, jfr, trigger);
        } else {
            throw new IllegalArgumentException("Unknown profile.snapshotMode '" + mode + "' (expected TAKE or LOAD)");
        }
    }

    /**
     * Profile {@code onTakeSnapshot}: seed state, then loop snapshots across the capture window with the
     * profiler attached to the live node.
     */
    private void profileTake(ProfiledCacheBackend backend, String aeronDir, String dataDir, String cacheHeap,
                             int cacheCount, int keySpace, int valueSizeBytes, String asprof, String asprofLib,
                             String allocInterval, long durationSeconds, int snapshotRounds, long durabilityTimeout,
                             Path jfr, SnapshotTrigger trigger) throws Exception {
        var profiler = new AsyncProfilerControl(asprof, asprofLib, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        JavaProcess cache = null;
        CacheGatewayLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            cache = CacheLauncher.launch(ProfiledCacheBackend.CACHE_MAIN,
                    backend.childEnv(aeronDir, dataDir), cacheHeap);

            driver = new CacheGatewayLoadDriver().start(aeronDir, backend.clustered(), GATEWAY_READY_TIMEOUT_SECONDS);
            driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS);
            var seeded = driver.seedEntries(cacheCount, keySpace, valueSizeBytes, SEED_TIMEOUT_SECONDS);

            // Warm the snapshot path (JIT the serialize code) with one snapshot before the capture window.
            trigger.snapshotAndAwait(durabilityTimeout);

            profiler.start(cache.pid(), jfr);
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(durationSeconds);
            var taken = 0;
            while (System.nanoTime() < deadline && (snapshotRounds <= 0 || taken < snapshotRounds)) {
                var durableMs = trigger.snapshotAndAwait(durabilityTimeout);
                taken++;
                log.info("Snapshot round {} durable in {}ms", taken, durableMs);
            }
            profiler.stop(cache.pid());

            assertTrue(taken > 0, "no snapshots were taken within the capture window");
            log.info("Took {} snapshots of {} seeded entries", taken, seeded);

            var params = new LinkedHashMap<String, Object>();
            params.put("snapshotMode", "TAKE");
            params.put("cacheCount", cacheCount);
            params.put("keySpace", keySpace);
            params.put("valueSizeBytes", valueSizeBytes);
            params.put("seededEntries", seeded);
            params.put("snapshotsTaken", taken);
            new ProfileReport("backend-snapshot", backend.label(), 0, durationSeconds, cache.pid(),
                    jfr.toString(), params)
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            CloseHelper.quietClose(driver);
            if (cache != null) {
                cache.close();
            }
            CloseHelper.quietClose(mediaDriver);
        }
    }

    /**
     * Profile {@code loadSnapshot}: seed and snapshot, stop the node, then relaunch it with the profiler as a
     * startup agent so cold recovery is captured. One gateway is kept across the bounce - its reconnecting cache
     * flips readiness back once the relaunched node has recovered, which is the barrier the profile stops on.
     */
    private void profileLoad(ProfiledCacheBackend backend, String aeronDir, String dataDir, String cacheHeap,
                             int cacheCount, int keySpace, int valueSizeBytes, String asprof, String asprofLib,
                             String allocInterval, long durabilityTimeout, boolean seedRecordingLog,
                             Path jfr, SnapshotTrigger trigger) throws Exception {
        var profiler = new AsyncProfilerControl(asprof, asprofLib, allocInterval);
        assertTrue(profiler.agentEnabled() || !profiler.enabled(),
                "LOAD mode needs the startup agent: set -Pprofile.asprofLib=/path/to/libasyncProfiler.so "
                        + "(recovery runs before an attach-based profiler could catch it)");

        ExternalMediaDriver mediaDriver = null;
        JavaProcess seedNode = null;
        JavaProcess recoverNode = null;
        CacheGatewayLoadDriver driver = null;
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            // Phase A: seed state and snapshot it, so there is a snapshot on disk to recover from.
            seedNode = CacheLauncher.launch(ProfiledCacheBackend.CACHE_MAIN,
                    backend.childEnv(aeronDir, dataDir), cacheHeap);
            driver = new CacheGatewayLoadDriver().start(aeronDir, backend.clustered(), GATEWAY_READY_TIMEOUT_SECONDS);
            driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS);
            var seeded = driver.seedEntries(cacheCount, keySpace, valueSizeBytes, SEED_TIMEOUT_SECONDS);
            trigger.snapshotAndAwait(durabilityTimeout);

            // Stop the node so recovery is a fresh cold start against the on-disk snapshot.
            seedNode.close();
            seedNode = null;
            if (seedRecordingLog) {
                // Node is stopped: rebuild the recording log from the snapshot so recovery is snapshot-only.
                trigger.seedRecordingLogFromSnapshot();
            }

            // Phase B: relaunch with the profiler as a startup agent so onStart -> loadSnapshot is captured.
            // Time the recovery window (launch -> serving) so the distilled allocation rate has a real
            // denominator; the agent profiles from JVM init, so this window is essentially what the JFR spans.
            var recoveryStart = System.nanoTime();
            recoverNode = CacheLauncher.launch(ProfiledCacheBackend.CACHE_MAIN,
                    backend.childEnv(aeronDir, dataDir), cacheHeap,
                    profiler.agentEnabled() ? List.of(profiler.agentJvmArg(jfr)) : List.of());

            // The reconnecting gateway flips readiness back once the relaunched node has recovered and serves.
            driver.awaitBackendReady(RECOVERY_READY_TIMEOUT_SECONDS);
            driver.setupCaches(cacheCount, CACHE_CREATE_TIMEOUT_SECONDS);
            log.info("Node recovered from snapshot and serving ({} entries seeded before snapshot)", seeded);

            // Stop (and flush) the agent's recording now, so shutdown-time snapshot work is excluded.
            profiler.stop(recoverNode.pid());
            var recoverySeconds = Math.max(1, Math.round((System.nanoTime() - recoveryStart) / 1e9));

            var params = new LinkedHashMap<String, Object>();
            params.put("snapshotMode", "LOAD");
            params.put("cacheCount", cacheCount);
            params.put("keySpace", keySpace);
            params.put("valueSizeBytes", valueSizeBytes);
            params.put("seededEntries", seeded);
            params.put("seedRecordingLogFromSnapshot", seedRecordingLog);
            new ProfileReport("backend-snapshot", backend.label(), 0, recoverySeconds, recoverNode.pid(),
                    jfr.toString(), params)
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            CloseHelper.quietClose(driver);
            if (recoverNode != null) {
                recoverNode.close();
            }
            if (seedNode != null) {
                seedNode.close();
            }
            CloseHelper.quietClose(mediaDriver);
        }
    }
}
