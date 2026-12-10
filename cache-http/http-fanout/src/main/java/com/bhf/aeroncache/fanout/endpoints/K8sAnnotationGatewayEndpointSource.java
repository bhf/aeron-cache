package com.bhf.aeroncache.fanout.endpoints;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import lombok.extern.log4j.Log4j2;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A {@link GatewayEndpointSource} that discovers gateways from Kubernetes pod annotations, so the
 * fan-out aggregator picks up gateway instances as they come and go without the operator maintaining a
 * static {@code GATEWAY_INFO_ADDRESSES} list.
 *
 * <p>Every pod carrying {@code aeroncache.io/gateway-info-scrape=true} is turned into a base URL of
 * {@code http://<podIP>:<aeroncache.io/gateway-info-port>}; the client appends {@code /gatewayInfo}
 * just as it does for env-configured endpoints. This mirrors the annotation-based pod discovery the
 * observability Prometheus already performs ({@code aeroncache.io/app-metrics-*}). Pod IPs are used
 * directly, and readiness is deliberately not required: the fleet view should still list a gateway
 * whose backend is down, and {@code /gatewayInfo} stays served during an outage.
 *
 * <p>The pod list is cached for a TTL and refreshed lazily on the request path: a call older than the
 * TTL triggers one inline refresh (single-flight, so concurrent requests do not stampede the API
 * server), and any API error leaves the last good snapshot in place rather than emptying the fleet.
 * The Kubernetes client is created lazily on the first refresh, so constructing the source (e.g. while
 * reading configuration) never opens a connection.
 */
@Log4j2
public final class K8sAnnotationGatewayEndpointSource implements GatewayEndpointSource {

    /** Pod annotation that opts a gateway into gateway-info discovery. */
    public static final String SCRAPE_ANNOTATION = "aeroncache.io/gateway-info-scrape";

    /** Pod annotation carrying the HTTP port that serves {@code /gatewayInfo}. */
    public static final String PORT_ANNOTATION = "aeroncache.io/gateway-info-port";

    /** Environment variable selecting the namespace to discover in; the pod's own namespace when unset. */
    public static final String NAMESPACE_ENV = "GATEWAY_INFO_DISCOVERY_NAMESPACE";

    /** Environment variable overriding the discovery cache TTL in milliseconds. */
    public static final String TTL_MS_ENV = "GATEWAY_INFO_DISCOVERY_TTL_MS";

    /** Default discovery cache TTL. */
    public static final long DEFAULT_TTL_MS = 10_000L;

    private final Duration ttl;
    private final Supplier<List<Pod>> podLister;
    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private record Snapshot(List<String> endpoints, long fetchedAtNanos) {
    }

    /**
     * Production constructor: discovers pods in {@code namespace} (or the pod's own namespace when
     * {@code null}) via a Kubernetes client created lazily on first use.
     *
     * @param namespace the namespace to list pods in, or {@code null} for the client's own namespace.
     * @param ttl       the discovery cache TTL.
     */
    public K8sAnnotationGatewayEndpointSource(String namespace, Duration ttl) {
        this(ttl, lazyPodLister(namespace));
    }

    /**
     * Test seam: discovers pods via the supplied lister rather than a Kubernetes client.
     *
     * @param ttl       the discovery cache TTL.
     * @param podLister supplies the current pods to consider.
     */
    K8sAnnotationGatewayEndpointSource(Duration ttl, Supplier<List<Pod>> podLister) {
        this.ttl = ttl;
        this.podLister = podLister;
    }

    /**
     * Build the source from the environment.
     *
     * @param env the environment lookup.
     * @return the source.
     */
    public static K8sAnnotationGatewayEndpointSource fromEnv(Function<String, String> env) {
        var namespace = trimToNull(env.apply(NAMESPACE_ENV));
        var ttlRaw = env.apply(TTL_MS_ENV);
        long ttlMs = ttlRaw == null || ttlRaw.isBlank() ? DEFAULT_TTL_MS : Long.parseLong(ttlRaw.trim());
        return new K8sAnnotationGatewayEndpointSource(namespace, Duration.ofMillis(ttlMs));
    }

    @Override
    public List<String> endpoints() {
        var current = snapshot.get();
        if (current != null && !isStale(current)) {
            return current.endpoints();
        }
        if (refreshing.compareAndSet(false, true)) {
            try {
                var fresh = toEndpoints(podLister.get());
                snapshot.set(new Snapshot(fresh, System.nanoTime()));
            } catch (Exception e) {
                log.warn("Gateway discovery refresh failed, keeping last known endpoints: {}", e.getMessage());
            } finally {
                refreshing.set(false);
            }
        }
        var latest = snapshot.get();
        return latest != null ? latest.endpoints() : List.of();
    }

    private boolean isStale(Snapshot current) {
        return System.nanoTime() - current.fetchedAtNanos() >= ttl.toNanos();
    }

    /**
     * Map the discovered pods to gateway base URLs, keeping only those annotated for gateway-info
     * discovery with a usable port and pod IP. Order follows the pod list.
     *
     * @param pods the pods to consider.
     * @return the gateway base URLs, e.g. {@code http://10.1.2.3:7070}.
     */
    static List<String> toEndpoints(List<Pod> pods) {
        List<String> endpoints = new ArrayList<>();
        if (pods == null) {
            return endpoints;
        }
        for (var pod : pods) {
            if (pod == null || pod.getMetadata() == null || pod.getStatus() == null) {
                continue;
            }
            Map<String, String> annotations = pod.getMetadata().getAnnotations();
            if (annotations == null || !"true".equals(annotations.get(SCRAPE_ANNOTATION))) {
                continue;
            }
            var port = trimToNull(annotations.get(PORT_ANNOTATION));
            var podIp = trimToNull(pod.getStatus().getPodIP());
            if (port == null || podIp == null) {
                continue;
            }
            endpoints.add("http://" + podIp + ":" + port);
        }
        return endpoints;
    }

    private static Supplier<List<Pod>> lazyPodLister(String namespace) {
        return new Supplier<>() {
            private volatile KubernetesClient client;

            @Override
            public List<Pod> get() {
                var ns = namespace != null ? namespace : client().getNamespace();
                var pods = ns != null ? client().pods().inNamespace(ns) : client().pods();
                return pods.list().getItems();
            }

            private KubernetesClient client() {
                var c = client;
                if (c == null) {
                    synchronized (this) {
                        if (client == null) {
                            client = new KubernetesClientBuilder().build();
                        }
                        c = client;
                    }
                }
                return c;
            }
        };
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
