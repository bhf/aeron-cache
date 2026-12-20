package com.bhf.aeroncache.profiling.backend;

import com.bhf.aeroncache.application.ClusterLauncher;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;

/**
 * A single-node RAFT cluster backend. One node is sufficient for gateway profiling and removes inter-node
 * replication from the picture. It attaches to the shared external media driver via the {@code LAUNCH_EMBEDDED}
 * / {@code AERON_DIR} env the orchestrator sets, so it launches no media driver of its own.
 */
public final class ClusteredBackend implements Backend {

    private static final Logger log = LogManager.getLogger(ClusteredBackend.class);

    private final String functionalityKey;

    public ClusteredBackend(String functionalityKey) {
        this.functionalityKey = functionalityKey;
    }

    @Override
    public void start() {
        log.info("Launching 1-node RAFT cluster (key={})", functionalityKey);
        ClusterLauncher.launchTestCluster(1, functionalityKey);
    }

    @Override
    public Map<String, String> gatewayEnv() {
        return Map.of(
                "CACHE_MODE", "RAFT",
                "CLUSTER_ADDRESSES", "localhost",
                "EGRESS_IP", "localhost");
    }

    @Override
    public String name() {
        return "clustered";
    }

    @Override
    public void close() {
        try {
            ClusterLauncher.shutdownCluster(functionalityKey + "_0");
        } catch (Exception e) {
            log.warn("Cluster shutdown failed (ignored)", e);
        }
    }
}
