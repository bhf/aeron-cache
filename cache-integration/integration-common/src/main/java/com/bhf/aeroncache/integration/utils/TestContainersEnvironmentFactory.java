package com.bhf.aeroncache.integration.utils;

import org.jetbrains.annotations.NotNull;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A factory for creating different combinations of Aeron Cache environments.
 */
public class TestContainersEnvironmentFactory {

    public static final long SHM_SIZE_MBS = 512L;

    /**
     * Aeron term buffer length applied to every backend container. The maximum Aeron and ring
     * buffer message length is {@code termLength / 8}, so {@code 128m} is required to carry the
     * large (~16MB) payloads exercised by the large item tests.
     */
    public static final String AERON_CACHE_TERM_LENGTH = "128m";
    public static final String JAVA_TOOL_OPTIONS =
            "-Daeron.debug.timeout=60s -Daeron.cache.term.length=" + AERON_CACHE_TERM_LENGTH;

    public static String getImageName(String imageName) {
        String registry = System.getProperty("aeroncache.image.registry", "");
        String tag = System.getProperty("aeroncache.image.tag", "latest");
        String fullImageName = imageName + ":" + tag;
        return registry.isEmpty() ? fullImageName : registry + "/" + fullImageName;
    }

    /**
     * Get containers for an AeronCache Cluster.
     *
     * @param nodes
     * @param network
     * @return
     */
    public static List<GenericContainer<?>> getClusteredCacheContainers(int nodes, Network network) {

        List<GenericContainer<?>> containers = new ArrayList<>();

        String clusterAddresses = getClusterAddresses(nodes);

        for (int i = 0; i < nodes; i++) {

            String name = "node" + i;
            String hostPath = "/tmp/aeron-cache/" + name + "-" + UUID.randomUUID();
            new File(hostPath).mkdirs();

            GenericContainer<?> container =
                    new GenericContainer<>(getImageName("aeroncache-cluster"))
                            .withNetwork(network)
                            .withNetworkAliases(name)
                            .withCreateContainerCmdModifier(cmd -> cmd.withHostName(name))
                            .withFileSystemBind(hostPath, "/tmp/data", BindMode.READ_WRITE)
                            .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                            .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                            .withEnv("CLUSTER_ADDRESSES", clusterAddresses)
                            .withEnv("CLUSTER_NODE", String.valueOf(i))
                            .withEnv("CLUSTER_PORT_BASE", "9000")
                            .withEnv("CACHE_MODE", "RAFT")
                            .withEnv("CACHE_DATA_DIR", "/tmp/data");

            containers.add(container);
        }

        return containers;
    }

    /**
     * Get containers for an AeronCache Cluster with dynamic cache creation enabled.
     *
     * @param nodes
     * @param network
     * @return
     */
    public static List<GenericContainer<?>> getClusteredDynamicallyCreatingCacheContainers(int nodes, Network network) {

        List<GenericContainer<?>> containers = new ArrayList<>();

        String clusterAddresses = getClusterAddresses(nodes);

        for (int i = 0; i < nodes; i++) {

            String name = "node" + i;
            String hostPath = "/tmp/aeron-cache/" + name + "-" + UUID.randomUUID();
            new File(hostPath).mkdirs();

            GenericContainer<?> container =
                    new GenericContainer<>(getImageName("aeroncache-cluster"))
                            .withNetwork(network)
                            .withNetworkAliases(name)
                            .withCreateContainerCmdModifier(cmd -> cmd.withHostName(name))
                            .withFileSystemBind(hostPath, "/tmp/data", BindMode.READ_WRITE)
                            .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                            .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                            .withEnv("CLUSTER_ADDRESSES", clusterAddresses)
                            .withEnv("CLUSTER_NODE", String.valueOf(i))
                            .withEnv("CLUSTER_PORT_BASE", "9000")
                            .withEnv("DYNAMIC_CACHE_CREATION", "true")
                            .withEnv("CACHE_MODE", "RAFT")
                            .withEnv("CACHE_DATA_DIR", "/tmp/data");

            containers.add(container);
        }

        return containers;
    }

    /**
     * Get a container for a single HTTP interface configured for using cluster mode.
     *
     * @param nodes
     * @param network
     * @return
     */
    /**
     * A single {@code node0} cluster container bound to a caller-supplied host directory, used by
     * the snapshot backward-compatibility harness. Unlike {@link #getClusteredCacheContainers} the
     * host path is explicit (not a random UUID) so the caller can archive it after capture, or mount
     * a previously captured artifact into it for restore.
     *
     * @param network  the shared docker network
     * @param hostPath host directory bound to {@code /tmp/data}; created if absent, and for restore
     *                 it already contains the extracted {@code node0/} data
     */
    public static GenericContainer<?> getSingleNodeClusterContainer(Network network, String hostPath) {
        new File(hostPath).mkdirs();
        return new GenericContainer<>(getImageName("aeroncache-cluster"))
                .withNetwork(network)
                .withNetworkAliases("node0")
                .withCreateContainerCmdModifier(cmd -> cmd.withHostName("node0"))
                .withFileSystemBind(hostPath, "/tmp/data", BindMode.READ_WRITE)
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", "node0")
                .withEnv("CLUSTER_NODE", "0")
                .withEnv("CLUSTER_PORT_BASE", "9000")
                .withEnv("CACHE_MODE", "RAFT")
                .withEnv("CACHE_DATA_DIR", "/tmp/data");
    }

    public static GenericContainer<?> getClusteredHTTPContainer(int nodes, Network network) {
        return getClusteredHTTPContainer(nodes, network, false);
    }

    /**
     * Get a container for a single HTTP interface configured for using cluster mode, optionally with
     * the near cache read endpoints enabled.
     *
     * @param nodes            the number of cluster nodes.
     * @param network          the shared docker network.
     * @param nearCacheEnabled whether to enable the near cache endpoints ({@code NEAR_CACHE_ENABLED}).
     * @return the configured container.
     */
    public static GenericContainer<?> getClusteredHTTPContainer(int nodes, Network network, boolean nearCacheEnabled) {
        String clusterAddresses = getClusterAddresses(nodes);

        return new GenericContainer<>(getImageName("aeroncache-http"))
                .withNetwork(network)
                .withNetworkAliases("cache-http-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7070)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", clusterAddresses)
                .withEnv("EGRESS_IP", "172.16.202.5")
                .withEnv("CACHE_MODE", "RAFT")
                .withEnv("NEAR_CACHE_ENABLED", Boolean.toString(nearCacheEnabled))
                .waitingFor(Wait.forHttp("/readiness"));
    }

    /**
     * Get a container for a single WS interface configured for using cluster mode.
     *
     * @param nodes
     * @param network
     * @return
     */
    public static GenericContainer<?> getClusteredWSContainer(int nodes, Network network) {
        return getClusteredWSContainer(nodes, network, false);
    }

    /**
     * Get a container for a single WS interface configured for using cluster mode, optionally with the
     * near cache (near-cache-backed hydration and management endpoints) enabled.
     *
     * @param nodes            the number of cluster nodes.
     * @param network          the shared docker network.
     * @param nearCacheEnabled whether to enable the near cache ({@code NEAR_CACHE_ENABLED}).
     * @return the configured container.
     */
    public static GenericContainer<?> getClusteredWSContainer(int nodes, Network network, boolean nearCacheEnabled) {
        String clusterAddresses = getClusterAddresses(nodes);

        return new GenericContainer<>(getImageName("aeroncache-ws"))
                .withNetwork(network)
                .withNetworkAliases("cache-ws-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7071)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", clusterAddresses)
                .withEnv("EGRESS_IP", "172.16.202.5")
                .withEnv("CACHE_MODE", "RAFT")
                .withEnv("NEAR_CACHE_ENABLED", Boolean.toString(nearCacheEnabled))
                .waitingFor(Wait.forHttp("/readiness/"));
    }

    /**
     * Get a container for a single SSE interface configured for using cluster mode.
     *
     * @param nodes
     * @param network
     * @return
     */
    public static GenericContainer<?> getClusteredSSEContainer(int nodes, Network network) {
        return getClusteredSSEContainer(nodes, network, false);
    }

    /**
     * Get a container for a single SSE interface configured for using cluster mode, optionally with the
     * near cache (near-cache-backed hydration and management endpoints) enabled.
     *
     * @param nodes            the number of cluster nodes.
     * @param network          the shared docker network.
     * @param nearCacheEnabled whether to enable the near cache ({@code NEAR_CACHE_ENABLED}).
     * @return the configured container.
     */
    public static GenericContainer<?> getClusteredSSEContainer(int nodes, Network network, boolean nearCacheEnabled) {
        String clusterAddresses = getClusterAddresses(nodes);

        return new GenericContainer<>(getImageName("aeroncache-sse"))
                .withNetwork(network)
                .withNetworkAliases("cache-sse-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7072)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", clusterAddresses)
                .withEnv("EGRESS_IP", "172.16.202.5")
                .withEnv("CACHE_MODE", "RAFT")
                .withEnv("REQUEST_PUB_HOST", "node0")
                .withEnv("NEAR_CACHE_ENABLED", Boolean.toString(nearCacheEnabled))
                .waitingFor(Wait.forHttp("/readiness/"));
    }

    /**
     * Get a container for a single AeronCache node.
     *
     * @param network
     * @return
     */
    public static GenericContainer<?> getEphemeralCacheContainer(Network network) {
        String name = "node0";
        String hostPath = "/tmp/aeron-cache/" + name + "-" + UUID.randomUUID();
        new File(hostPath).mkdirs();

        return new GenericContainer<>(getImageName("aeroncache-cluster"))
                .withNetwork(network)
                .withNetworkAliases(name)
                .withCreateContainerCmdModifier(cmd -> cmd.withHostName(name))
                .withFileSystemBind(hostPath, "/tmp/data", BindMode.READ_WRITE)
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_NODE", "0")
                .withEnv("CACHE_MODE", "SINGLE")
                .withEnv("CACHE_DATA_DIR", "/tmp/data")
                .withEnv("EPHEMERAL_REQUEST_ENDPOINT", "0.0.0.0:8075")
                .withEnv("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", name + ":8076")
                .withEnv("AERON_IMAGE_LIVENESS_TIMEOUT_SECONDS", "2");
    }

    /**
     * Get a container for a single AeronCache node with dynamic cache creation enabled.
     *
     * @param network
     * @return
     */
    public static GenericContainer<?> getEphemeralDynamicallyCreatingCacheContainer(Network network) {
        String name = "node0";
        String hostPath = "/tmp/aeron-cache/" + name + "-" + UUID.randomUUID();
        new File(hostPath).mkdirs();

        return new GenericContainer<>(getImageName("aeroncache-cluster"))
                .withNetwork(network)
                .withNetworkAliases(name)
                .withCreateContainerCmdModifier(cmd -> cmd.withHostName(name))
                .withFileSystemBind(hostPath, "/tmp/data", BindMode.READ_WRITE)
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_NODE", "0")
                .withEnv("DYNAMIC_CACHE_CREATION", "true")
                .withEnv("CACHE_MODE", "SINGLE")
                .withEnv("CACHE_DATA_DIR", "/tmp/data")
                .withEnv("EPHEMERAL_REQUEST_ENDPOINT", "0.0.0.0:8075")
                .withEnv("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", name + ":8076")
                .withEnv("AERON_IMAGE_LIVENESS_TIMEOUT_SECONDS", "2");
    }

    /**
     * Get a container for a single HTTP interface configured for single node mode.
     *
     * @param network
     * @return
     */
    public static GenericContainer<?> getEphemeralCacheHTTPContainer(Network network) {
        return getEphemeralCacheHTTPContainer(network, false);
    }

    /**
     * Get a container for a single HTTP interface configured for single node mode, optionally with the
     * near cache read endpoints enabled.
     *
     * @param network          the shared docker network.
     * @param nearCacheEnabled whether to enable the near cache endpoints ({@code NEAR_CACHE_ENABLED}).
     * @return the configured container.
     */
    public static GenericContainer<?> getEphemeralCacheHTTPContainer(Network network, boolean nearCacheEnabled) {
        return new GenericContainer<>(getImageName("aeroncache-http"))
                .withNetwork(network)
                .withNetworkAliases("cache-http-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7070)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", "node0")
                .withEnv("CACHE_MODE", "SINGLE")
                .withEnv("EPHEMERAL_REQUEST_ENDPOINT", "node0:8075")
                .withEnv("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", "node0:8076")
                .withEnv("AERON_IMAGE_LIVENESS_TIMEOUT_SECONDS", "2")
                .withEnv("NEAR_CACHE_ENABLED", Boolean.toString(nearCacheEnabled))
                .waitingFor(Wait.forHttp("/readiness"));
    }

    /**
     * Get a container for a single WS interface configured for single node mode.
     *
     * @param network
     * @return
     */
    public static GenericContainer<?> getEphemeralCacheWSContainer(Network network) {
        return new GenericContainer<>(getImageName("aeroncache-ws"))
                .withNetwork(network)
                .withNetworkAliases("cache-ws-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7071)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", "node0")
                .withEnv("CACHE_MODE", "SINGLE")
                .withEnv("EPHEMERAL_REQUEST_ENDPOINT", "node0:8075")
                .withEnv("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", "node0:8076")
                .withEnv("AERON_IMAGE_LIVENESS_TIMEOUT_SECONDS", "2")
                .waitingFor(Wait.forHttp("/readiness/"));
    }

    /**
     * Get a container for a single SSE interface configured for single node mode.
     *
     * @param network
     * @return
     */
    public static GenericContainer<?> getEphemeralCacheSSEContainer(Network network) {
        return new GenericContainer<>(getImageName("aeroncache-sse"))
                .withNetwork(network)
                .withNetworkAliases("cache-sse-client")
                .withSharedMemorySize(SHM_SIZE_MBS * 1024L * 1024L)
                .withExposedPorts(7072)
                .withEnv("JAVA_TOOL_OPTIONS", JAVA_TOOL_OPTIONS)
                .withEnv("CLUSTER_ADDRESSES", "node0")
                .withEnv("CACHE_MODE", "SINGLE")
                .withEnv("EPHEMERAL_REQUEST_ENDPOINT", "node0:8075")
                .withEnv("EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", "node0:8076")
                .withEnv("AERON_IMAGE_LIVENESS_TIMEOUT_SECONDS", "2")
                .waitingFor(Wait.forHttp("/readiness/"));
    }

    /**
     * Build the AeronCache cluster addresses based on the number of nodes.
     *
     * @param nodes
     * @return
     */
    private static @NotNull String getClusterAddresses(int nodes) {
        return IntStream.range(0, nodes)
                .mapToObj(i -> "node" + i)
                .collect(Collectors.joining(","));
    }

}
