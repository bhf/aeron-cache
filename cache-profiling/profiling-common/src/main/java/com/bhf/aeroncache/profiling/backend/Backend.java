package com.bhf.aeroncache.profiling.backend;

import java.util.Map;

/**
 * A cache backend stood up in the (unprofiled) orchestrator JVM for the gateway under test to run against:
 * either a 1-node RAFT cluster or an ephemeral cache. Both attach to the shared external media driver, so the
 * only extra wiring a backend exposes is the environment the gateway child needs to connect to it.
 */
public interface Backend extends AutoCloseable {

    /** Start the backend. Returns once startup has been initiated; readiness is confirmed by the load driver's warm-up. */
    void start() throws Exception;

    /** Environment the gateway child JVM needs to connect to this backend (cache mode, endpoints, addresses). */
    Map<String, String> gatewayEnv();

    /** Short scenario-label name, e.g. {@code clustered} or {@code ephemeral}. */
    String name();

    @Override
    void close();
}
