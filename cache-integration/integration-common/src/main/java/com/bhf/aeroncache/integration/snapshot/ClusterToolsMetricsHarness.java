package com.bhf.aeroncache.integration.snapshot;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/**
 * Testcontainers harness for the Aeron media-driver counter metrics tests. Boots a single clustered node,
 * a co-located clustertools sidecar pointed at that node's running media driver, and an HTTP interface in
 * front of the node, then publishes the sidecar's {@code /prometheus} to the host so a test can drive cache
 * traffic over HTTP and read the node's counters (types 2000 / 2200) as formatted metric families.
 *
 * <p>Reuses the container-wiring primitives of {@link SnapshotClusterHarness} (node, sidecar, HTTP
 * interface, aeron-dir discovery, coverage dump, host-dir cleanup) so the two harnesses stay in step, but
 * keeps the metric-specific boot and handle out of the snapshot harness.
 */
public final class ClusterToolsMetricsHarness {

    private ClusterToolsMetricsHarness() {
    }

    /**
     * A live single clustered node, its co-located clustertools sidecar and an HTTP interface in front of
     * the node, with the sidecar's Prometheus scrape published to the host.
     */
    public static final class LiveMetricsCluster implements AutoCloseable {
        private final SnapshotHttp http;
        private final String prometheusBaseUri;
        private final int prometheusPort;
        private final Network network;
        private final GenericContainer<?> node;
        private final GenericContainer<?> clustertools;
        private final GenericContainer<?> httpContainer;
        private final String hostPath;

        private LiveMetricsCluster(SnapshotHttp http, String prometheusBaseUri, int prometheusPort,
                                   Network network, GenericContainer<?> node, GenericContainer<?> clustertools,
                                   GenericContainer<?> httpContainer, String hostPath) {
            this.http = http;
            this.prometheusBaseUri = prometheusBaseUri;
            this.prometheusPort = prometheusPort;
            this.network = network;
            this.node = node;
            this.clustertools = clustertools;
            this.httpContainer = httpContainer;
            this.hostPath = hostPath;
        }

        /** HTTP helper bound to the cache's HTTP interface, for driving cache operations. */
        public SnapshotHttp http() {
            return http;
        }

        /** Scheme and host of the clustertools sidecar's Prometheus scrape, without the port. */
        public String prometheusBaseUri() {
            return prometheusBaseUri;
        }

        /** Mapped host port of the clustertools sidecar's Prometheus scrape. */
        public int prometheusPort() {
            return prometheusPort;
        }

        @Override
        public void close() {
            SnapshotClusterHarness.dumpCoverage(httpContainer, clustertools);
            httpContainer.stop();
            clustertools.stop();
            node.stop();
            network.close();
            SnapshotClusterHarness.deleteRecursively(Path.of(hostPath));
        }
    }

    /**
     * Boot a single clustered node, its co-located clustertools sidecar (pointed at the node's running
     * media driver so its {@code /prometheus} formats that driver's Aeron counters) and the HTTP interface
     * in front of the node. The sidecar's {@code 7080} is published on node0 - the sidecar shares node0's
     * network namespace - so the host can scrape {@code /prometheus} directly.
     *
     * @return a live handle the caller must {@link LiveMetricsCluster#close close} when done.
     */
    public static LiveMetricsCluster start() throws IOException, InterruptedException {
        return start(false);
    }

    /**
     * As {@link #start()}, with the HTTP interface's near cache optionally enabled. Near caching is what
     * lets a cold read prime a cluster subscription, which is how the subscription-metric tests (type 2200)
     * drive subscribe / update / unsubscribe traffic over HTTP.
     */
    public static LiveMetricsCluster start(boolean httpNearCacheEnabled) throws IOException, InterruptedException {
        String hostPath = SnapshotClusterHarness.HOST_ROOT + "/metrics-" + UUID.randomUUID();
        new File(hostPath).mkdirs();

        Network network = Network.newNetwork();
        GenericContainer<?> node = SnapshotClusterHarness.clusterNode(network, hostPath)
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withIpcMode("shareable"));
        node.addExposedPort(7080);

        GenericContainer<?> clustertools = null;
        GenericContainer<?> http = null;
        try {
            node.start();
            String aeronDir = SnapshotClusterHarness.discoverAeronDir(node);
            System.out.println("Discovered node0 aeron dir: " + aeronDir);

            clustertools = metricsSidecar(node, aeronDir);
            http = SnapshotClusterHarness.httpInterface(network, httpNearCacheEnabled);
            clustertools.start();
            http.start();

            String httpBase = "http://" + http.getHost() + ":" + http.getMappedPort(7070);
            SnapshotHttp client = new SnapshotHttp(httpBase);
            client.awaitReady(Duration.ofMinutes(2));

            String prometheusBaseUri = "http://" + node.getHost();
            int prometheusPort = node.getMappedPort(7080);
            return new LiveMetricsCluster(client, prometheusBaseUri, prometheusPort, network, node,
                    clustertools, http, hostPath);
        } catch (RuntimeException e) {
            if (http != null) {
                SnapshotClusterHarness.dumpCoverage(http, clustertools);
                http.stop();
            }
            if (clustertools != null) {
                clustertools.stop();
            }
            node.stop();
            network.close();
            SnapshotClusterHarness.deleteRecursively(Path.of(hostPath));
            throw e;
        }
    }

    /**
     * The clustertools sidecar wired for metric scraping: the standard sidecar additionally told the node's
     * media-driver directory via {@code AERON_DIR}, so its {@code /prometheus} reads that driver's counters
     * rather than a default location.
     */
    private static GenericContainer<?> metricsSidecar(GenericContainer<?> node, String aeronDir) {
        GenericContainer<?> sidecar = SnapshotClusterHarness.clustertoolsSidecar(node);
        if (aeronDir != null) {
            sidecar.withEnv("AERON_DIR", aeronDir);
        }
        return sidecar;
    }
}
