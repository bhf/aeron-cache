package com.bhf.aeroncache.profiling.snapshot;

import io.aeron.cluster.ClusterTool;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Triggers and confirms snapshots on the profiled single-node cluster child, in process, against its cluster
 * directory ({@code <dataDir>/cluster}). A snapshot is requested through {@link ClusterTool#snapshot} - the same
 * toggle the product {@code POST /api/v1/snapshot} endpoint drives - which makes the running node's clustered
 * service perform {@code onTakeSnapshot} on its service thread (the path under profile). Because the ClusterTool
 * toggle's return does not mean the snapshot is durable, durability is confirmed the way the snapshot soak and
 * scheduler do it: by watching the cluster recording log grow (a snapshot appends recording-log entries).
 */
final class SnapshotTrigger {

    private static final Logger log = LogManager.getLogger(SnapshotTrigger.class);

    /** Each recording-log entry is a fixed 64 bytes; a snapshot appends entries, so the file grows. */
    private static final long RECORDING_LOG_ENTRY_BYTES = 64;

    private final File clusterDir;
    private final Path recordingLog;

    SnapshotTrigger(String dataDir) {
        // CacheNodeApplication lays the single node's data out under <CACHE_DATA_DIR>/node<id>/cluster (baseDir =
        // new File(baseDirectory, "node" + nodeId); clusterDir = new File(baseDir, "cluster")). The profiled
        // clustered backend pins CLUSTER_NODE=0, so the cluster dir - holding cluster-mark.dat and recording.log,
        // which ClusterTool needs - is node0/cluster, not cluster.
        this.clusterDir = new File(new File(dataDir, "node0"), "cluster");
        this.recordingLog = clusterDir.toPath().resolve("recording.log");
    }

    /**
     * Request one snapshot and block until it is durable (the recording log grows) or {@code timeoutSeconds}
     * elapses. Returns the time spent waiting for durability, in milliseconds, purely for logging.
     *
     * @throws IllegalStateException if the toggle was rejected or the snapshot did not persist in time.
     */
    long snapshotAndAwait(long timeoutSeconds) throws IOException {
        var entriesBefore = recordingLogEntries();
        var start = System.nanoTime();
        if (!ClusterTool.snapshot(clusterDir, System.out)) {
            throw new IllegalStateException("ClusterTool.snapshot toggle was rejected for " + clusterDir);
        }
        var deadline = start + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (recordingLogEntries() <= entriesBefore) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Snapshot did not persist within " + timeoutSeconds
                        + "s: recording log " + recordingLog + " did not grow beyond " + entriesBefore + " entries");
            }
            LockSupport.parkNanos(50_000_000L);
        }
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    /**
     * Rewrite the recording log from the latest snapshot (offline; the node must be stopped). After this a boot
     * can only recover from the snapshot, not from replaying the log past it - so the load profile reflects pure
     * {@code loadSnapshot} work rather than log replay.
     */
    void seedRecordingLogFromSnapshot() {
        log.info("Seeding recording log from latest snapshot so recovery is snapshot-only: {}", clusterDir);
        ClusterTool.seedRecordingLogFromSnapshot(clusterDir);
    }

    private long recordingLogEntries() throws IOException {
        if (!Files.exists(recordingLog)) {
            return 0;
        }
        return Files.size(recordingLog) / RECORDING_LOG_ENTRY_BYTES;
    }
}
