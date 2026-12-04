package com.bhf.aeroncache.integration;

import com.bhf.aeroncache.application.ClusterLauncher;
import com.bhf.aeroncache.integration.config.BackendTestContainers;
import com.bhf.aeroncache.integration.coverage.IntegrationCoverage;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.containers.GenericContainer;

@AllArgsConstructor
@Getter
public class BackendTestResource implements ExtensionContext.Store.CloseableResource {

    private String baseHttpUri;
    private int httpPort;
    private String baseWsUri;
    private int wsPort;
    private String baseSSEUri;
    private int ssePort;
    private String baseHttpNearUri;
    private int httpNearPort;

    private String functionalityKey;
    private boolean useTestContainers;
    private final BackendTestContainers containers;

    /**
     * When true the backend is an externally managed, already-running environment (for example an
     * Aeron Cache cluster deployed onto Kubernetes) that this test run neither started nor owns.
     * In that case {@link #close()} is a no-op - the tests must not tear the environment down.
     */
    private boolean external;

    /**
     * Build a resource pointing at an externally managed, already-running backend. No containers or
     * embedded processes are owned, so {@link #close()} does nothing.
     */
    public static BackendTestResource forExternalEnvironment(String baseHttpUri, int httpPort,
                                                             String baseWsUri, int wsPort,
                                                             String baseSSEUri, int ssePort,
                                                             String baseHttpNearUri, int httpNearPort,
                                                             String functionalityKey) {
        return new BackendTestResource(baseHttpUri, httpPort, baseWsUri, wsPort, baseSSEUri, ssePort,
                baseHttpNearUri, httpNearPort, functionalityKey, false, null, true);
    }

    @Override
    public void close() {
        System.out.println("Shutting down backend...");

        if (external) {
            System.out.println("External environment - leaving backend running");
            return;
        }

        if(!useTestContainers){
            System.out.println("Shutting down embedded environment");
            shutdownEmbeddedBackend();
        }
        else{
            System.out.println("Shutting down TestContainers environment");

            // Dump JaCoCo coverage from each backend JVM over its tcpserver port BEFORE stopping the
            // container - the dump needs a live JVM. No-op unless coverage is enabled.
            containers.clusterContainers().forEach(IntegrationCoverage::dump);
            IntegrationCoverage.dump(containers.httpContainer());
            IntegrationCoverage.dump(containers.wsContainer());
            IntegrationCoverage.dump(containers.sseContainer());

            containers.clusterContainers().forEach(genericContainer -> {
                shutdownContainer(genericContainer);
            });

            if (containers.httpContainer() != null) {
                shutdownContainer(containers.httpContainer());
            }
            if (containers.wsContainer() != null) {
                shutdownContainer(containers.wsContainer());
            }
            if (containers.sseContainer() != null) {
                shutdownContainer(containers.sseContainer());
            }
        }
    }

    private static void shutdownContainer(GenericContainer<?> genericContainer) {
        var aliases = genericContainer.getDockerImageName();
        System.out.println("Shutting down container running image: "+aliases);
        genericContainer.stop();
    }

    private void shutdownEmbeddedBackend() {
        try {
            System.out.println("Shutting down Aeron Cache Cluster");

            System.out.println("Shutting down Node0");
            var node0Exit = ClusterLauncher.shutdownCluster(functionalityKey + "_0/node0/cluster/");

            System.out.println("Node 0 exit code: " + node0Exit);

            if (node0Exit != 0) {
                System.out.println("Shutting down Node1");
                var node1Exit = ClusterLauncher.shutdownCluster(functionalityKey + "_1/node1/cluster/");

                System.out.println("Node 1 exit code: " + node1Exit);
                if (node1Exit != 0) {
                    System.out.println("Shutting down Node2");
                    var node2Exit = ClusterLauncher.shutdownCluster(functionalityKey + "_2/node2/cluster/");

                    System.out.println("NODE 2 EXIT CODE: " + node2Exit);
                } else {
                    System.out.println("PRIMARY NODE WAS NODE 1");
                }
            } else {
                System.out.println("PRIMARY NODE WAS NODE 0");
            }

        } catch (Throwable e) {
            System.err.println("Error during cluster shutdown: " + e.getMessage());
            e.printStackTrace();
        }
    }

    public void updateWSMappings(String mappedHost, Integer mappedPort) {
        this.baseWsUri = mappedHost;
        this.wsPort = mappedPort;
    }

    public void updateHTTPMappings(String mappedHost, Integer mappedPort) {
        this.baseHttpUri = mappedHost;
        this.httpPort = mappedPort;
    }

    public void updateSSEMappings(String mappedHost, Integer mappedPort) {
        this.baseSSEUri = mappedHost;
        this.ssePort = mappedPort;
    }
}
