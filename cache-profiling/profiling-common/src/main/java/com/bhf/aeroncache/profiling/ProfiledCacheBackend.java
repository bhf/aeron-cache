package com.bhf.aeroncache.profiling;

import com.bhf.aeroncache.application.CacheNodeApplication;
import com.bhf.aeroncache.profiling.backend.Backends;
import com.bhf.aeroncache.profiling.backend.CacheLauncher;

import java.util.HashMap;
import java.util.Map;

/**
 * Resolves the {@code -Pprofile.backend} axis to the backend cache that is forked as the profiled child JVM.
 * The counterpart to {@link Backends}, which stands a backend up <em>in</em> the orchestrator for a gateway
 * profile; here the backend is the thing being profiled, so this instead describes how to launch it as its own
 * process (via {@link CacheLauncher}) and which backend mode the orchestrator's gateway must connect in.
 * <p>
 * Both modes attach to the shared external media driver ({@code LAUNCH_EMBEDDED=false} + {@code AERON_DIR}) and
 * use the same {@link CacheNodeApplication} entry point production uses, switching on {@code CACHE_MODE}. The
 * endpoints are pinned so the orchestrator's gateway (which connects on {@code localhost}) and the cache child
 * agree regardless of the runner's hostname resolution.
 */
public enum ProfiledCacheBackend {

    /** A single-node RAFT cluster node. The gateway connects in clustered mode. */
    CLUSTERED(true) {
        @Override
        public Map<String, String> childEnv(String aeronDir, String dataDir) {
            var env = commonEnv(aeronDir);
            env.put("CACHE_MODE", "RAFT");
            env.put("CLUSTER_NODE", "0");
            env.put("CLUSTER_ADDRESSES", "localhost");
            env.put("EGRESS_IP", "localhost");
            // Node data (archive, cluster log) lands here; kept under build/ so clean wipes it.
            env.put("CACHE_DATA_DIR", dataDir);
            return env;
        }
    },

    /** An unclustered (ephemeral) cache. The gateway connects in unclustered mode. */
    EPHEMERAL(false) {
        @Override
        public Map<String, String> childEnv(String aeronDir, String dataDir) {
            var env = commonEnv(aeronDir);
            env.put("CACHE_MODE", "EPHEMERAL");
            // Pin the response-channel endpoints so the gateway's unclustered connector (localhost:8075 /
            // localhost:8076) and the ephemeral cache agree; the cache's default response control host is the
            // box's hostname, which need not be localhost.
            env.put("EPHEMERAL_REQUEST_ENDPOINT", "0.0.0.0:8075");
            env.put("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", "localhost:8076");
            return env;
        }
    };

    /** The cache entry point forked as the child JVM; the same main production launches, mode chosen by env. */
    public static final String CACHE_MAIN = "com.bhf.aeroncache.application.CacheNodeApplication";

    private final boolean clustered;

    ProfiledCacheBackend(boolean clustered) {
        this.clustered = clustered;
    }

    public static ProfiledCacheBackend from(String name) {
        return switch (name.toLowerCase()) {
            case "clustered" -> CLUSTERED;
            case "ephemeral" -> EPHEMERAL;
            default -> throw new IllegalArgumentException(
                    "Unknown profile.backend '" + name + "' (expected 'clustered' or 'ephemeral')");
        };
    }

    /** Whether the orchestrator's gateway must connect to this backend in clustered mode. */
    public boolean clustered() {
        return clustered;
    }

    /** Short scenario-label name, e.g. {@code clustered} or {@code ephemeral}. */
    public String label() {
        return name().toLowerCase();
    }

    /** The environment the cache child JVM needs: cache mode, endpoints and the shared media-driver directory. */
    public abstract Map<String, String> childEnv(String aeronDir, String dataDir);

    private static Map<String, String> commonEnv(String aeronDir) {
        var env = new HashMap<String, String>();
        // Attach to the orchestrator's shared external media driver rather than launching an embedded one.
        env.put("LAUNCH_EMBEDDED", "false");
        env.put("AERON_DIR", aeronDir);
        return env;
    }
}
