package com.bhf.aeroncache.fanout.endpoints;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the pod-annotation to endpoint mapping and the lazy-TTL / last-good-on-error caching of
 * {@link K8sAnnotationGatewayEndpointSource}.
 */
class K8sAnnotationGatewayEndpointSourceTest {

    private static Pod pod(String name, String podIp, Map<String, String> annotations) {
        return new PodBuilder()
                .withNewMetadata().withName(name).withAnnotations(annotations).endMetadata()
                .withNewStatus().withPodIP(podIp).endStatus()
                .build();
    }

    @Test
    void mapsOnlyAnnotatedPodsWithPortAndIpToBaseUrls() {
        // Arrange - a scrape-opted gateway, a non-opted pod, one missing its port, and one with no IP yet.
        var pods = List.of(
                pod("http-a", "10.0.0.1", Map.of(
                        K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                        K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7070")),
                pod("not-a-gateway", "10.0.0.2", Map.of("other", "x")),
                pod("missing-port", "10.0.0.3", Map.of(
                        K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true")),
                pod("pending", null, Map.of(
                        K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                        K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7071")));

        // Act
        var endpoints = K8sAnnotationGatewayEndpointSource.toEndpoints(pods);

        // Assert - only the fully-annotated, IP-bearing gateway becomes a base URL.
        assertEquals(List.of("http://10.0.0.1:7070"), endpoints);
    }

    @Test
    void cachesWithinTtlAndRefreshesAfterExpiry() {
        // Arrange - a lister whose result changes between calls, behind a zero TTL so each call refreshes.
        var ref = new AtomicReference<List<Pod>>(List.of(
                pod("ws-a", "10.0.0.9", Map.of(
                        K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                        K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7071"))));
        var calls = new AtomicInteger();
        Supplier<List<Pod>> lister = () -> {
            calls.incrementAndGet();
            return ref.get();
        };
        var source = new K8sAnnotationGatewayEndpointSource(Duration.ZERO, lister);

        // Act / Assert - first call discovers the WS gateway.
        assertEquals(List.of("http://10.0.0.9:7071"), source.endpoints());

        // A zero TTL means the next call re-lists and picks up the changed set.
        ref.set(List.of(
                pod("sse-a", "10.0.0.10", Map.of(
                        K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                        K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7072"))));
        assertEquals(List.of("http://10.0.0.10:7072"), source.endpoints());
        assertEquals(2, calls.get());
    }

    @Test
    void servesCachedResultWithinTtlWithoutRelisting() {
        // Arrange - a long TTL so a second call inside the window must not hit the lister again.
        var calls = new AtomicInteger();
        Supplier<List<Pod>> lister = () -> {
            calls.incrementAndGet();
            return List.of(pod("http-a", "10.0.0.1", Map.of(
                    K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                    K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7070")));
        };
        var source = new K8sAnnotationGatewayEndpointSource(Duration.ofHours(1), lister);

        // Act
        var first = source.endpoints();
        var second = source.endpoints();

        // Assert - the second call is served from cache.
        assertEquals(first, second);
        assertEquals(1, calls.get());
    }

    @Test
    void keepsLastGoodSnapshotWhenRefreshThrows() {
        // Arrange - the lister succeeds once, then fails, behind a zero TTL that forces a refresh attempt.
        var fail = new java.util.concurrent.atomic.AtomicBoolean(false);
        Supplier<List<Pod>> lister = () -> {
            if (fail.get()) {
                throw new RuntimeException("API server unreachable");
            }
            return List.of(pod("http-a", "10.0.0.1", Map.of(
                    K8sAnnotationGatewayEndpointSource.SCRAPE_ANNOTATION, "true",
                    K8sAnnotationGatewayEndpointSource.PORT_ANNOTATION, "7070")));
        };
        var source = new K8sAnnotationGatewayEndpointSource(Duration.ZERO, lister);

        // Act - prime the cache, then make the next refresh fail.
        var primed = source.endpoints();
        fail.set(true);
        var afterFailure = source.endpoints();

        // Assert - the failed refresh falls back to the last good snapshot rather than emptying it.
        assertEquals(List.of("http://10.0.0.1:7070"), primed);
        assertEquals(primed, afterFailure);
    }

    @Test
    void emptyWhenFirstRefreshFails() {
        // Arrange - the very first discovery fails, with nothing cached yet.
        Supplier<List<Pod>> lister = () -> {
            throw new RuntimeException("API server unreachable");
        };
        var source = new K8sAnnotationGatewayEndpointSource(Duration.ZERO, lister);

        // Act
        var endpoints = source.endpoints();

        // Assert - no endpoints, rather than a null or a propagated exception.
        assertTrue(endpoints.isEmpty());
    }
}
