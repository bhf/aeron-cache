package com.bhf.aeroncache.integration;

import com.bhf.aeroncache.application.ClusterLauncher;
import com.bhf.aeroncache.http.application.HttpApplication;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.BackendTestContainers;
import com.bhf.aeroncache.integration.coverage.IntegrationCoverage;
import com.bhf.aeroncache.integration.utils.TestContainersEnvironmentFactory;
import com.bhf.aeroncache.sse.application.SSEApplication;
import com.bhf.aeroncache.ws.application.WebsocketApplication;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.extension.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;

import java.util.ArrayList;
import java.util.List;

public class BackendTestLauncher implements BeforeAllCallback, ParameterResolver {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(BackendTestLauncher.class);

    private static final String BACKEND_KEY = "backend";
    public static final int NODES = 1;

    /**
     * When set to {@code true} the tests run against an externally managed, already-running backend
     * (for example an Aeron Cache cluster deployed onto Kubernetes) instead of starting TestContainers
     * or an embedded environment. The interface host/port are read from the {@code aeroncache.*.host} /
     * {@code aeroncache.*.port} system properties (see {@link #getExternalBackendTestResource}).
     */
    public static final String EXTERNAL_ENV_PROPERTY = "aeroncache.integration.externalEnv";

    private static String functionalityKey;

    @Override
    public void beforeAll(ExtensionContext context) {

        var extensionContextRoot = context.getRoot();
        var extensionContextStore = extensionContextRoot.getStore(NAMESPACE);

        BackendTestConfig config =
                context.getRequiredTestClass()
                        .getAnnotation(BackendTestConfig.class);

        functionalityKey = getFunctionalityKey(config);

        extensionContextStore.getOrComputeIfAbsent(functionalityKey, key -> {
            try {
                if (useExternalEnvironment()) {
                    return getExternalBackendTestResource(config);
                }
                return config.useTestContainersEnvironment() ? getTestContainersTestResource(config)
                        : getEmbeddedBackendTestResource(config);
            } catch (Exception e) {
                e.printStackTrace();
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Whether the tests should target an externally managed, already-running backend.
     *
     * @return true if the {@link #EXTERNAL_ENV_PROPERTY} system property is set to {@code true}
     */
    private static boolean useExternalEnvironment() {
        return Boolean.parseBoolean(System.getProperty(EXTERNAL_ENV_PROPERTY, "false"));
    }

    /**
     * Build a {@link BackendTestResource} pointing at an externally managed, already-running backend.
     * Nothing is started or owned by the test run - the interface host/port are read from system
     * properties, defaulting to a localhost port-forward of the standard interface ports. Only the
     * interfaces enabled by the test's {@link BackendTestConfig} have their URIs populated.
     *
     * @param config the test's backend configuration
     * @return a resource whose {@link BackendTestResource#close()} is a no-op
     */
    private static BackendTestResource getExternalBackendTestResource(BackendTestConfig config) {
        System.out.println("Using external (already-running) backend environment for " + config);

        var baseHttpUri = "http://localhost";
        var baseWsUri = "ws://localhost";
        var baseSseUri = "http://localhost";
        var baseHttpNearUri = "http://localhost";
        int httpPort = 0;
        int wsPort = 0;
        int ssePort = 0;
        int httpNearPort = 0;

        if (config.httpEnabled()) {
            baseHttpUri = "http://" + externalHost("http");
            httpPort = externalPort("http", 7070);
        }
        if (config.wsEnabled()) {
            baseWsUri = "ws://" + externalHost("ws");
            wsPort = externalPort("ws", 7071);
        }
        if (config.sseEnabled()) {
            baseSseUri = "http://" + externalHost("sse");
            ssePort = externalPort("sse", 7072);
        }
        if (config.httpNearCacheEnabled()) {
            // The near cache endpoints are served by the main HTTP interface (NEAR_CACHE_ENABLED), so
            // they default to the HTTP interface's host/port. A dedicated aeroncache.httpNear.* override
            // is still honoured if supplied.
            baseHttpNearUri = "http://" + System.getProperty("aeroncache.httpNear.host", externalHost("http"));
            httpNearPort = Integer.parseInt(System.getProperty("aeroncache.httpNear.port",
                    String.valueOf(externalPort("http", 7070))));
        }

        return BackendTestResource.forExternalEnvironment(baseHttpUri, httpPort, baseWsUri, wsPort,
                baseSseUri, ssePort, baseHttpNearUri, httpNearPort, functionalityKey);
    }

    private static String externalHost(String iface) {
        return System.getProperty("aeroncache." + iface + ".host", "localhost");
    }

    private static int externalPort(String iface, int defaultPort) {
        return Integer.parseInt(System.getProperty("aeroncache." + iface + ".port", String.valueOf(defaultPort)));
    }

    /**
     * Create the backend environment using TestContainers.
     *
     * @param config
     * @return
     */
    private BackendTestResource getTestContainersTestResource(BackendTestConfig config) {
        System.out.println("Using TestContainers Environment for "+config);
        Network network = Network.newNetwork();

        if (config.useClusteredMode()) {
            return setupClusteredEnvironment(config, network);
        } else {
            return setupEphemeralCacheEnvironment(config, network);
        }
    }

    /**
     * Sets up the clustered environment.
     *
     * @param config
     * @param network
     * @return
     */
    private static @NotNull BackendTestResource setupClusteredEnvironment(BackendTestConfig config, Network network) {
        System.out.println("Starting AeronCache Cluster...");
        List<GenericContainer<?>> cacheNodes = !config.dynamicCacheCreationEnabled() ?
                TestContainersEnvironmentFactory.getClusteredCacheContainers(NODES, network) :
                TestContainersEnvironmentFactory.getClusteredDynamicallyCreatingCacheContainers(NODES, network);

        cacheNodes.forEach(c -> IntegrationCoverage.instrument(c, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS));
        cacheNodes.forEach(GenericContainer::start);

        var baseHttpUri = "http://localhost";
        var baseHttpNearUri = "http://localhost";
        var baseWsUri = "ws://localhost";
        var baseSseUri = "http://localhost";
        int httpPort = 0;
        int httpNearPort = 0;
        int wsPort = 0;
        int ssePort = 0;

        GenericContainer<?> httpContainer = null;
        GenericContainer<?> wsContainer = null;
        GenericContainer<?> sseContainer = null;

        if (config.httpEnabled()) {
            httpContainer = TestContainersEnvironmentFactory.getClusteredHTTPContainer(NODES, network, config.httpNearCacheEnabled());
            IntegrationCoverage.instrument(httpContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            httpContainer.start();
            baseHttpUri = "http://"+httpContainer.getHost();
            httpPort = httpContainer.getMappedPort(7070);
        }
        if (config.wsEnabled()) {
            wsContainer = TestContainersEnvironmentFactory.getClusteredWSContainer(NODES, network, config.streamingNearCacheEnabled());
            IntegrationCoverage.instrument(wsContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            wsContainer.start();
            baseWsUri = "ws://"+wsContainer.getHost();
            wsPort = wsContainer.getMappedPort(7071);
        }
        if (config.sseEnabled()) {
            sseContainer = TestContainersEnvironmentFactory.getClusteredSSEContainer(NODES, network, config.streamingNearCacheEnabled());
            IntegrationCoverage.instrument(sseContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            sseContainer.start();
            baseSseUri = "http://"+sseContainer.getHost();
            ssePort = sseContainer.getMappedPort(7072);
        }
        if (config.httpNearCacheEnabled()){
            // The near cache endpoints are now served by the main HTTP interface when NEAR_CACHE_ENABLED
            // is set, so they share the HTTP container's host and port.
            baseHttpNearUri = baseHttpUri;
            httpNearPort = httpPort;
        }

        var backendTestContainers = new BackendTestContainers(cacheNodes, httpContainer, wsContainer, sseContainer);
        return new BackendTestResource(baseHttpUri, httpPort, baseWsUri, wsPort, baseSseUri, ssePort, baseHttpNearUri,
                httpNearPort, functionalityKey, true, backendTestContainers, false);
    }

    private static @NotNull BackendTestResource setupEphemeralCacheEnvironment(BackendTestConfig config, Network network) {
        System.out.println("Starting AeronCache SingleNode...");
        GenericContainer<?> cacheNode = !config.dynamicCacheCreationEnabled() ?
                TestContainersEnvironmentFactory.getEphemeralCacheContainer(network):
                TestContainersEnvironmentFactory.getEphemeralDynamicallyCreatingCacheContainer(network);

        List<GenericContainer<?>> cacheNodeList = new ArrayList<>();
        cacheNodeList.add(cacheNode);
        IntegrationCoverage.instrument(cacheNode, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
        cacheNode.start();

        var baseHttpUri = "http://localhost";
        var baseHttpNearUri = "http://localhost";
        var baseWsUri = "ws://localhost";
        var baseSseUri = "http://localhost";
        int httpPort = 0;
        int httpNearPort = 0;
        int wsPort = 0;
        int ssePort = 0;

        GenericContainer<?> httpContainer = null;
        GenericContainer<?> wsContainer = null;
        GenericContainer<?> sseContainer = null;

        if (config.httpEnabled()) {
            httpContainer = TestContainersEnvironmentFactory.getEphemeralCacheHTTPContainer(network, config.httpNearCacheEnabled());
            IntegrationCoverage.instrument(httpContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            httpContainer.start();
            baseHttpUri = "http://"+httpContainer.getHost();
            httpPort = httpContainer.getMappedPort(7070);
        }
        if (config.wsEnabled()) {
            wsContainer = TestContainersEnvironmentFactory.getEphemeralCacheWSContainer(network);
            IntegrationCoverage.instrument(wsContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            wsContainer.start();
            baseWsUri = "ws://"+wsContainer.getHost();
            wsPort = wsContainer.getMappedPort(7071);
        }
        if (config.sseEnabled()) {
            sseContainer = TestContainersEnvironmentFactory.getEphemeralCacheSSEContainer(network);
            IntegrationCoverage.instrument(sseContainer, TestContainersEnvironmentFactory.JAVA_TOOL_OPTIONS);
            sseContainer.start();
            baseSseUri = "http://"+sseContainer.getHost();
            ssePort = sseContainer.getMappedPort(7072);
        }
        if (config.httpNearCacheEnabled()){
            // The near cache endpoints are now served by the main HTTP interface when NEAR_CACHE_ENABLED
            // is set, so they share the HTTP container's host and port.
            baseHttpNearUri = baseHttpUri;
            httpNearPort = httpPort;
        }

        var backendTestContainers = new BackendTestContainers(cacheNodeList, httpContainer, wsContainer, sseContainer);
        return new BackendTestResource(baseHttpUri, httpPort, baseWsUri, wsPort, baseSseUri, ssePort, baseHttpNearUri,
                httpNearPort, functionalityKey, true, backendTestContainers, false);
    }

    /**
     * Create an embedded backend environment.
     *
     * @param config
     * @return
     */
    @NotNull
    private static BackendTestResource getEmbeddedBackendTestResource(BackendTestConfig config) {
        if(config.useClusteredMode()){
            System.out.println("Starting AeronCache Cluster...");
            ClusterLauncher.launchTestCluster(3, functionalityKey);
        }
        else{
            System.out.println("Starting AeronCache Singlenode...");

        }

        var baseHttpUri = "http://localhost";
        var baseWsUri = "ws://localhost";
        int httpPort = 0;
        int wsPort = 0;
        int ssePort = 0;

        if (config.httpEnabled()) {
            httpPort = HttpApplication.startHTTPInterface(0, config.useClusteredMode());
        }
        if (config.wsEnabled()) {
            wsPort = WebsocketApplication.startWebsocketInterface(0);
        }
        if (config.sseEnabled()) {
            ssePort = SSEApplication.startSSEInterface(null, 0);
        }

        return new BackendTestResource(baseHttpUri, httpPort, baseWsUri, wsPort, baseHttpUri, ssePort,
                null, 0, functionalityKey, false, null, false);
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) throws ParameterResolutionException {
        return parameterContext.getParameter()
                .getType()
                .equals(BackendTestResource.class);
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) throws ParameterResolutionException {
        return extensionContext.getStore(NAMESPACE)
                .get(functionalityKey, BackendTestResource.class);
    }

    /**
     * Build a functionality key indicating the combination of backend functionality this environment is initialized for.
     *
     * @param config
     * @return
     */
    private static String getFunctionalityKey(BackendTestConfig config) {
        var functionalityKeyBuilder = new StringBuilder(BACKEND_KEY + "_http");

        if (config.wsEnabled()) {
            functionalityKeyBuilder.append("_ws");
        }
        if (config.sseEnabled()) {
            functionalityKeyBuilder.append("_sse");
        }
        if(config.dynamicCacheCreationEnabled()){
            functionalityKeyBuilder.append("_dyn");
        }
        if (config.streamingNearCacheEnabled()) {
            functionalityKeyBuilder.append("_near");
        }

        return functionalityKeyBuilder.toString();
    }

}
