package com.bhf.aeroncache.profiling.gateway;

import com.bhf.aeroncache.profiling.util.JavaProcess;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Launches a gateway {@code main} as the profiled child JVM and waits until its listen port is open. The
 * child reuses the orchestrator's classpath (so the gateway class is already resolvable) and runs with the
 * project's preview/add-opens flags plus whatever backend/media-driver environment it is given.
 */
public final class GatewayLauncher {

    private static final Logger log = LogManager.getLogger(GatewayLauncher.class);

    private GatewayLauncher() {
    }

    public static JavaProcess launch(String mainClass, int port, Map<String, String> env, String maxHeap,
                                     long readyTimeoutMillis) throws IOException {
        var jvmArgs = List.of(
                "--enable-preview",
                "--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED",
                "--add-opens", "java.base/java.util.zip=ALL-UNNAMED",
                // async-profiler attaches to this child as a dynamically loaded JVM TI agent; permit it
                // explicitly so the attach keeps working (and without warning) on current and future JDKs.
                "-XX:+EnableDynamicAgentLoading",
                "-Xmx" + maxHeap);

        log.info("Launching gateway {} on port {} (env {})", mainClass, port, env);
        var process = JavaProcess.launch(mainClass, jvmArgs, env, List.of());

        if (!JavaProcess.awaitTcpPort("localhost", port, readyTimeoutMillis)) {
            process.close();
            throw new IllegalStateException("Gateway port " + port + " not open within " + readyTimeoutMillis + "ms");
        }
        log.info("Gateway listening on port {} (pid {})", port, process.pid());
        return process;
    }
}
