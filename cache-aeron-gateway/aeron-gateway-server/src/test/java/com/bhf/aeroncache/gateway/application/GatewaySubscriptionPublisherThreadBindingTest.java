package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Pins each subscribe callback to the sink of the thread that invokes it. Response writers are single-thread
 * owned, so anything the publisher runs synchronously inside {@code subscribeToCache} (the ingress thread) must go
 * to the ingress sink, and anything run from a cluster callback (the egress thread) must go to the egress sink.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("GatewaySubscriptionPublisher - ingress/egress sink binding")
class GatewaySubscriptionPublisherThreadBindingTest {

    private static final String NEAR_SESSION = "gateway-near-cache";
    private static final String CACHE = "cache-1";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    NearCacheManager<Object> nearCacheManager;

    @Mock
    AeronCache cluster;

    /** Records what one sink received; copies flyweight fields since the carrier is reused. */
    private static final class RecordingSink {
        final List<String> updateKeys = new ArrayList<>();
        int acks;
        int failures;

        GatewaySessionSink sink() {
            return new GatewaySessionSink(update -> updateKeys.add(keyText(update.key())), () -> acks++, v -> failures++);
        }

        boolean isUntouched() {
            return updateKeys.isEmpty() && acks == 0 && failures == 0;
        }
    }

    /** The carrier's key is a reused byte-backed flyweight, so materialise a stable String to record. */
    private static String keyText(Reusable<?> key) {
        if (key == null) {
            return null;
        }
        return key instanceof TextValue text ? text.asText() : String.valueOf(key.value());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void givenLocalCopy(Map<String, Object> entries) {
        NearCache nearCache = mock(NearCache.class, CALLS_REAL_METHODS);
        lenient().doReturn(entries).when(nearCache).snapshot();
        lenient().doAnswer(call -> entries.get(call.getArgument(0))).when(nearCache).get(any());
        lenient().when(nearCacheManager.get(CACHE)).thenReturn(nearCache);
    }

    private CacheSubscriptionResult<?, ?, ?> successEob(String requestId) {
        var result = mock(CacheSubscriptionResult.class);
        when(result.getRequestId()).thenReturn(requestId);
        when(result.getStatus()).thenReturn(CacheOperationStatus.SUCCESS);
        when(result.isEob()).thenReturn(true);
        return result;
    }

    private static Map<String, Object> twoEntries() {
        var entries = new LinkedHashMap<String, Object>();
        entries.put("k1", "v1");
        entries.put("k2", "v2");
        return entries;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("Without a near cache, a subscribe that sends nothing to the cluster acks on the ingress sink")
    void nothingSentToClusterAcksOnIngress() {
        // Arrange - a first subscriber establishes the cluster subscription for the cache
        var sut = new GatewaySubscriptionPublisher(rbPublisher);
        sut.subscribeToCache(cluster, new RecordingSink().sink(), new RecordingSink().sink(), List.of(CACHE),
                null, SubscriptionMode.FULL, "client-1", "req-1", false);
        var ingress = new RecordingSink();
        var egress = new RecordingSink();

        // Act - a second non-hydrating subscriber shares it, so nothing is sent and the ack is immediate
        sut.subscribeToCache(cluster, ingress.sink(), egress.sink(), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-2", "req-2", false);

        // Assert
        assertEquals(1, ingress.acks, "the immediate ack runs on the calling (ingress) thread");
        assertTrue(egress.isUntouched(), "nothing may be written through the egress writer from the ingress thread");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A cold primer acks on egress; a deferred subscriber acks on ingress and is hydrated on egress")
    void coldPrimerAndDeferredSubscriberUseThreadBoundSinks() {
        // Arrange
        var sut = new GatewaySubscriptionPublisher(rbPublisher, nearCacheManager, NEAR_SESSION);
        givenLocalCopy(twoEntries());
        var primerIngress = new RecordingSink();
        var primerEgress = new RecordingSink();
        var deferredIngress = new RecordingSink();
        var deferredEgress = new RecordingSink();

        // Act - the primer claims the cold cache, then a second subscriber arrives mid-prime
        sut.subscribeToCache(cluster, primerIngress.sink(), primerEgress.sink(), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-primer", "req-primer", true);
        sut.subscribeToCache(cluster, deferredIngress.sink(), deferredEgress.sink(), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-deferred", "req-deferred", true);

        // Assert - the deferred subscriber rides immediately (ingress ack) but is not hydrated yet
        assertEquals(1, deferredIngress.acks);
        assertTrue(deferredIngress.updateKeys.isEmpty());
        assertTrue(deferredEgress.isUntouched());
        assertTrue(primerIngress.isUntouched(), "a primer is acked on cluster confirmation, never on ingress");

        // Act - the primer's snapshot completes on the egress thread
        sut.handleCacheSubscribeResponse((CacheSubscriptionResult) successEob("req-primer"));

        // Assert - the primer's ack and the deferred drain both go to the egress sinks
        assertEquals(1, primerEgress.acks);
        assertTrue(primerIngress.isUntouched());
        assertEquals(List.of("k1", "k2"), deferredEgress.updateKeys, "the deferred drain runs on the egress thread");
        assertEquals(0, deferredEgress.acks, "the deferred subscriber was already acked on ingress");
        assertTrue(deferredIngress.updateKeys.isEmpty());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A hydrating subscriber on a ready cache is replayed and acked on the ingress sink")
    void readyCacheReplaysAndAcksOnIngress() {
        // Arrange - prime the cache to ready
        var sut = new GatewaySubscriptionPublisher(rbPublisher, nearCacheManager, NEAR_SESSION);
        givenLocalCopy(twoEntries());
        sut.subscribeToCache(cluster, new RecordingSink().sink(), new RecordingSink().sink(), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-primer", "req-primer", true);
        sut.handleCacheSubscribeResponse((CacheSubscriptionResult) successEob("req-primer"));
        var ingress = new RecordingSink();
        var egress = new RecordingSink();

        // Act
        sut.subscribeToCache(cluster, ingress.sink(), egress.sink(), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-2", "req-2", true);

        // Assert
        assertEquals(List.of("k1", "k2"), ingress.updateKeys, "the ready replay runs on the ingress thread");
        assertEquals(1, ingress.acks);
        assertTrue(egress.isUntouched());
    }
}
