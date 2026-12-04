package com.bhf.aeroncache.integration.coverage;

import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

import java.io.File;
import java.util.UUID;

/**
 * Collects JaCoCo coverage from the backend JVMs that run inside TestContainers.
 *
 * <p>The production code under test (cluster, HTTP/WS/SSE interfaces) runs in separate container
 * JVMs, so the test task's own JaCoCo agent cannot see it. Instead we start a JaCoCo agent
 * <em>inside</em> each container in {@code output=tcpserver} mode: the agent holds coverage in
 * memory and listens on {@link #AGENT_PORT} on the container's loopback. Before a container is
 * stopped we run the JaCoCo CLI inside the container to dump that data to a file, then copy the file
 * out to the host. A Gradle {@code JacocoReport} then maps those exec files onto the production
 * modules' classfiles.
 *
 * <p>tcpserver (rather than {@code output=file,dumponexit=true}) is used deliberately: the file mode
 * writes in a JVM shutdown hook, which is lost if the container is SIGKILL'd before the hook
 * finishes. Dumping while the JVM is still healthy does not depend on a clean shutdown.
 *
 * <p>The dump runs <em>inside</em> the container and the exec file is pulled out with
 * {@code copyFileFromContainer}, so the agent port is never published to the host. Publishing it
 * adds it to the container's exposed-port set, and the interface containers' HTTP readiness wait can
 * then probe the agent's binary port instead of the service port and never go ready. Keeping the
 * port internal also makes this behave the same on CI and on Docker Desktop, where container IPs are
 * not routable from the host.
 *
 * <p>Entirely opt-in and off by default: unless {@link #ENABLED_PROP} is {@code true}, every method
 * here is a no-op and containers run exactly as before. The test task sets the system properties
 * (see the {@code -PcoverageIt} wiring in the integration module's build).
 */
public final class IntegrationCoverage {

    /** {@code true} to instrument backend containers and dump their coverage. */
    public static final String ENABLED_PROP = "aeroncache.coverage.enabled";
    /** Host path to the JaCoCo agent jar (org.jacoco.agent:runtime) copied into each container. */
    public static final String AGENT_JAR_PROP = "aeroncache.coverage.agentJar";
    /** Host path to the JaCoCo CLI jar (org.jacoco.cli:nodeps) copied into each container. */
    public static final String CLI_JAR_PROP = "aeroncache.coverage.cliJar";
    /** Host directory the dumped {@code .exec} files are written to. */
    public static final String OUTPUT_DIR_PROP = "aeroncache.coverage.outputDir";

    /** Port the in-container JaCoCo agent listens on (container-internal; never published). */
    public static final int AGENT_PORT = 6300;

    private static final String AGENT_PATH = "/agent/jacocoagent.jar";
    private static final String CLI_PATH = "/agent/jacococli.jar";
    private static final String IN_CONTAINER_EXEC = "/tmp/jacoco-dump.exec";

    private IntegrationCoverage() {
    }

    public static boolean enabled() {
        return Boolean.parseBoolean(System.getProperty(ENABLED_PROP, "false"));
    }

    /**
     * The {@code -javaagent} option that starts the in-container agent in tcpserver mode. Limited to
     * {@code com.bhf.*} so only our own classes are instrumented (cheaper, and keeps the report to
     * the code we care about).
     */
    public static String agentVmOption() {
        return "-javaagent:" + AGENT_PATH
                + "=output=tcpserver,address=*,port=" + AGENT_PORT
                + ",includes=com.bhf.*";
    }

    /**
     * When coverage is enabled, copy the agent and CLI jars into {@code container} and append the
     * {@code -javaagent} option to {@code JAVA_TOOL_OPTIONS}. Must be called before the container is
     * started. A no-op (returns the container unchanged) when coverage is disabled.
     *
     * @param container           the backend container about to be started
     * @param baseJavaToolOptions the {@code JAVA_TOOL_OPTIONS} the factory already applied, which we
     *                            extend rather than replace
     */
    public static <T extends GenericContainer<?>> T instrument(T container, String baseJavaToolOptions) {
        if (!enabled() || container == null) {
            return container;
        }
        container.withCopyFileToContainer(MountableFile.forHostPath(requiredJar(AGENT_JAR_PROP)), AGENT_PATH);
        container.withCopyFileToContainer(MountableFile.forHostPath(requiredJar(CLI_JAR_PROP)), CLI_PATH);
        container.withEnv("JAVA_TOOL_OPTIONS", baseJavaToolOptions + " " + agentVmOption());
        return container;
    }

    private static String requiredJar(String property) {
        String path = System.getProperty(property);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException(ENABLED_PROP + "=true but " + property + " is not set");
        }
        return path;
    }

    /**
     * Dump coverage from a still-running container to a {@code .exec} file under
     * {@link #OUTPUT_DIR_PROP}. Runs the JaCoCo CLI inside the container to pull the data from the
     * in-process agent, then copies the resulting file out to the host. Must be called before the
     * container is stopped. A no-op when coverage is disabled or the container is not running. Never
     * throws: a failed dump logs and is swallowed so it cannot fail an otherwise-green teardown.
     */
    public static void dump(GenericContainer<?> container) {
        if (!enabled() || container == null || !container.isRunning()) {
            return;
        }
        String image = container.getDockerImageName();
        try {
            // Clear JAVA_TOOL_OPTIONS for the dump JVM: otherwise it inherits the container's value and
            // tries to start its own agent on the same tcpserver port (already held by the app), aborting.
            String dumpCommand = "JAVA_TOOL_OPTIONS= java -jar " + CLI_PATH + " dump"
                    + " --address 127.0.0.1 --port " + AGENT_PORT
                    + " --destfile " + IN_CONTAINER_EXEC;
            Container.ExecResult result = container.execInContainer("sh", "-c", dumpCommand);
            if (result.getExitCode() != 0) {
                System.err.println("Coverage dump failed for " + image + " (exit " + result.getExitCode()
                        + "): " + result.getStderr());
                return;
            }

            File dir = new File(System.getProperty(OUTPUT_DIR_PROP, "build/jacoco-it"));
            // noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String safeImage = image.replaceAll("[^a-zA-Z0-9._-]", "_");
            File out = new File(dir, safeImage + "-" + UUID.randomUUID() + ".exec");
            container.copyFileFromContainer(IN_CONTAINER_EXEC, out.getAbsolutePath());
            System.out.println("Dumped container coverage: " + image + " -> " + out.getAbsolutePath());
        } catch (Exception e) {
            System.err.println("Failed to dump coverage from " + image + ": " + e.getMessage());
        }
    }
}
