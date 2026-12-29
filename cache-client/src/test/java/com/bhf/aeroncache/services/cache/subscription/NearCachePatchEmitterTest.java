package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;

/**
 * {@link NearCachePatchEmitter} turns whole-value near-cache updates into merge-patch deltas. {@code baseline}
 * reads the warm copy's prior value to diff against, and {@code emit} chooses between a PATCH_ITEM delta, a full
 * ADD_ITEM baseline/fallback, and dropping an empty (no-change) delta - recording the outcome on the metrics.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class NearCachePatchEmitterTest {

    @Mock
    NearCacheManager<Object> nearCacheManager;

    @Mock
    NearCache<String, Object> nearCache;

    MeterRegistry registry;
    SubscriptionMetrics metrics;

    final String cacheId = "cache-1";
    final String key = "someKey";
    final String requestId = "req-1";

    @BeforeEach
    void setup() {
        registry = new SimpleMeterRegistry();
        metrics = new SubscriptionMetrics();
        // register() wires the registry so the recordNearPatch counter is live rather than a no-op.
        metrics.register(registry, "cache", true, zeroStats());
    }

    @Test
    @HappyPath
    @DisplayName("baseline returns the warm copy's prior string value for a non-cluster-patch update")
    void shouldReturnWarmCopyBaseline() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);
        when(nearCacheManager.get(cacheId)).thenReturn(nearCache);
        when(nearCache.get(key)).thenReturn("{\"a\":1}");

        // Act
        var baseline = sut.baseline(false, cacheId, key, "{\"a\":2}");

        // Assert
        assertEquals("{\"a\":1}", baseline);
    }

    @Test
    @DisplayName("baseline is null for a cluster patch, a null manager, or a non-string value")
    void shouldReturnNullBaselineWhenNothingToDiff() {
        // Arrange
        var withManager = new NearCachePatchEmitter(nearCacheManager, metrics);
        var withoutManager = new NearCachePatchEmitter(null, metrics);

        // Act / Assert
        assertNull(withManager.baseline(true, cacheId, key, "{\"a\":2}"), "cluster patch is not diffed");
        assertNull(withoutManager.baseline(false, cacheId, key, "{\"a\":2}"), "no near cache to diff against");
        assertNull(withManager.baseline(false, cacheId, key, 123), "non-string value is not diffed");
        verifyNoInteractions(nearCacheManager);
    }

    @Test
    @DisplayName("baseline is null when the warm copy has no entry or a non-string prior value")
    void shouldReturnNullBaselineWhenWarmCopyHasNoStringValue() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);

        // Act / Assert - no warm cache for the id
        when(nearCacheManager.get(cacheId)).thenReturn(null);
        assertNull(sut.baseline(false, cacheId, key, "{\"a\":2}"));

        // Act / Assert - warm cache holds a non-string prior value
        when(nearCacheManager.get(cacheId)).thenReturn(nearCache);
        when(nearCache.get(key)).thenReturn(42);
        assertNull(sut.baseline(false, cacheId, key, "{\"a\":2}"));
    }

    @Test
    @HappyPath
    @DisplayName("emit sends a full ADD_ITEM baseline and records 'baseline' when there is no prior value")
    void shouldEmitBaselineWhenNoPrior() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);
        var delegate = mock(Consumer.class);
        var subscriber = new KeyFilteredConsumer("s", Set.of(key), true, delegate);

        // Act
        sut.emit(subscriber, new StreamingUpdate(), cacheId, key, null, "{\"a\":1}", requestId);

        // Assert
        var event = captureEmitted(delegate);
        assertEquals(CacheUpdateEvent.EventType.ADD_ITEM, event.eventType());
        assertEquals("{\"a\":1}", event.itemValue());
        assertEquals(1.0, patchCount("baseline"));
    }

    @Test
    @HappyPath
    @DisplayName("emit sends a PATCH_ITEM delta and records 'delta' when the value changed")
    void shouldEmitDeltaWhenValueChanged() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);
        var delegate = mock(Consumer.class);
        var subscriber = new KeyFilteredConsumer("s", Set.of(key), true, delegate);

        // Act
        sut.emit(subscriber, new StreamingUpdate(), cacheId, key, "{\"a\":1}", "{\"a\":2}", requestId);

        // Assert
        var event = captureEmitted(delegate);
        assertEquals(CacheUpdateEvent.EventType.PATCH_ITEM, event.eventType());
        assertEquals(1.0, patchCount("delta"));
    }

    @Test
    @DisplayName("emit drops an unchanged value, waking no subscriber, and records 'suppressed'")
    void shouldSuppressUnchangedValue() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);
        var delegate = mock(Consumer.class);
        var subscriber = new KeyFilteredConsumer("s", Set.of(key), true, delegate);

        // Act
        sut.emit(subscriber, new StreamingUpdate(), cacheId, key, "{\"a\":1}", "{\"a\":1}", requestId);

        // Assert
        verifyNoInteractions(delegate);
        assertEquals(1.0, patchCount("suppressed"));
    }

    @Test
    @DisplayName("emit falls back to a full ADD_ITEM and records 'full_fallback' when the patch cannot be built")
    void shouldFallBackToFullValueWhenPatchFails() {
        // Arrange
        var sut = new NearCachePatchEmitter(nearCacheManager, metrics);
        var delegate = mock(Consumer.class);
        var subscriber = new KeyFilteredConsumer("s", Set.of(key), true, delegate);

        // Act - unparseable JSON forces the merge-patch computer to fail
        sut.emit(subscriber, new StreamingUpdate(), cacheId, key, "{", "{{", requestId);

        // Assert
        var event = captureEmitted(delegate);
        assertEquals(CacheUpdateEvent.EventType.ADD_ITEM, event.eventType());
        assertEquals("{{", event.itemValue());
        assertEquals(1.0, patchCount("full_fallback"));
    }

    private StreamingUpdate captureEmitted(Consumer delegate) {
        var captor = ArgumentCaptor.forClass(StreamingUpdate.class);
        verify(delegate).accept(captor.capture());
        return captor.getValue();
    }

    private double patchCount(String outcome) {
        return registry.counter(WebGatewayMetrics.NEAR_PATCHES, "domain", "cache", "outcome", outcome).count();
    }

    private SubscriptionMetrics.Stats zeroStats() {
        return new SubscriptionMetrics.Stats() {
            public double subscriptionCount(boolean keyed) { return 0; }
            public double nearSubscriberCount(boolean keyed) { return 0; }
            public double patchSubscriberCount() { return 0; }
            public double subscriberSessionCount() { return 0; }
            public double warmNearCacheCount() { return 0; }
        };
    }
}
