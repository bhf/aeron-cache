package com.bhf.aeroncache.profiling.backend;

import com.bhf.aeroncache.profiling.util.JavaProcess;
import com.bhf.aeroncache.profiling.gateway.GatewayLauncher;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Launches a backend cache {@code main} as the profiled child JVM. The counterpart to {@link GatewayLauncher}:
 * here the thing under profile is the cache (a 1-node RAFT cluster node or an ephemeral cache), while the
 * gateway, the shared external media driver and the binary load driver all live in the (unprofiled)
 * orchestrator. The child reuses the orchestrator's classpath (so the cache main and its map-cache SPI are
 * already resolvable) and runs with the project's preview/add-opens flags plus the backend environment it is
 * given (cache mode, endpoints, media-driver directory).
 * <p>
 * Unlike {@link GatewayLauncher} there is no TCP health port to wait on: the cache speaks only Aeron/UDP, so
 * readiness is confirmed downstream by the orchestrator's gateway reporting the backend connected and the load
 * driver's cache-create round-tripping.
 */
public final class CacheLauncher {

    private static final Logger log = LogManager.getLogger(CacheLauncher.class);

    private CacheLauncher() {
    }

    public static JavaProcess launch(String mainClass, Map<String, String> env, String maxHeap) throws IOException {
        return launch(mainClass, env, maxHeap, List.of());
    }

    /**
     * Launch the cache child with extra JVM args prepended to the standard set. This is how the snapshot
     * <em>load</em> profile attaches async-profiler as a startup {@code -agentpath} agent: recovery
     * ({@code onStart} -&gt; {@code loadSnapshot}) runs before an attach-based profiler could catch it, so the
     * profiler must already be running when the JVM reaches {@code main}.
     *
     * @param extraJvmArgs args placed before the standard preview/add-opens/heap args, e.g. an {@code -agentpath}.
     */
    public static JavaProcess launch(String mainClass, Map<String, String> env, String maxHeap,
                                     List<String> extraJvmArgs) throws IOException {
        var jvmArgs = new ArrayList<>(extraJvmArgs);
        jvmArgs.add("--enable-preview");
        jvmArgs.add("--add-opens");
        jvmArgs.add("java.base/jdk.internal.misc=ALL-UNNAMED");
        jvmArgs.add("--add-opens");
        jvmArgs.add("java.base/java.util.zip=ALL-UNNAMED");
        // async-profiler attaches to this child as a dynamically loaded JVM TI agent; permit it
        // explicitly so the attach keeps working (and without warning) on current and future JDKs.
        jvmArgs.add("-XX:+EnableDynamicAgentLoading");
        jvmArgs.add("-Xmx" + maxHeap);

        log.info("Launching cache {} as profiled child JVM (env {}, extraJvmArgs {})", mainClass, env, extraJvmArgs);
        var process = JavaProcess.launch(mainClass, jvmArgs, env, List.of());
        log.info("Cache child started (pid {})", process.pid());
        return process;
    }
}
