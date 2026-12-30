package com.bhf.aeroncache.integration.chaos;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;

/** Polls the cluster in the background and records how long it spent degraded. */
public final class ClusterMonitor implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(ClusterMonitor.class);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);

    private final ClusterProbe probe;
    private final Thread thread;

    private volatile ClusterProbe.Snapshot latest;
    private volatile long degradedAtNanos;
    private volatile long recoveredAtNanos;

    public ClusterMonitor(ClusterProbe probe) {
        this.probe = probe;
        this.thread = Thread.ofPlatform().name("chaos-cluster-monitor").daemon().start(this::poll);
    }

    private void poll() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                var snapshot = probe.snapshot();
                if (Thread.currentThread().isInterrupted()) {
                    // Closing cut the probe short, so what it saw says nothing about the cluster.
                    return;
                }
                if (!snapshot.equals(latest)) {
                    log.info("Cluster state: {}", snapshot.members());
                }
                if (!snapshot.healthy() && degradedAtNanos == 0) {
                    degradedAtNanos = System.nanoTime();
                }
                if (snapshot.healthy() && latest != null && !latest.healthy()) {
                    recoveredAtNanos = System.nanoTime();
                }
                latest = snapshot;
                Thread.sleep(POLL_INTERVAL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean healthy() {
        return latest != null && latest.healthy();
    }

    public ClusterProbe.Snapshot latest() {
        return latest;
    }

    /** Whether any member was ever seen out of the cluster. */
    public boolean sawDegradation() {
        return degradedAtNanos != 0;
    }

    /** From first seeing the cluster degraded to last seeing it recover, or null if it has not. */
    public Duration degradedFor() {
        return sawDegradation() && healthy() ? Duration.ofNanos(recoveredAtNanos - degradedAtNanos) : null;
    }

    @Override
    public void close() throws InterruptedException {
        thread.interrupt();
        thread.join();
    }
}
