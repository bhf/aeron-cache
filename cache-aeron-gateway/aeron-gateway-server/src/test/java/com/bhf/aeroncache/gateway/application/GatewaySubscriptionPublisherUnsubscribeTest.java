package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@DisplayName("GatewaySubscriptionPublisher - unsubscribe confirmation")
class GatewaySubscriptionPublisherUnsubscribeTest {

    private static final String CACHE = "cache-1";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    AeronCache cluster;

    private static GatewaySessionSink sink(Runnable ack) {
        return new GatewaySessionSink(u -> { }, ack, v -> { });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    @DisplayName("A late unsubscribe confirmation doesn't wipe a subscriber that re-registered the cache in between")
    void lateUnsubscribeConfirmationKeepsResubscriber() {
        // Arrange - the last subscriber leaves (cluster unsubscribe in flight), then a new one re-subscribes
        var sut = new GatewaySubscriptionPublisher(rbPublisher);
        sut.subscribeToCache(cluster, sink(() -> { }), sink(() -> { }), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-1", "req-1", false);
        sut.unsubscribeSession(cluster, "unsub-1", "client-1", CACHE);
        sut.subscribeToCache(cluster, sink(() -> { }), sink(() -> { }), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-2", "req-2", false);

        // Act - the confirmation for the earlier unsubscribe lands
        var unsubscribed = mock(CacheUnsubscribeResult.class);
        lenient().when(unsubscribed.getRequestId()).thenReturn("unsub-1");
        lenient().when(unsubscribed.getStatus()).thenReturn(CacheOperationStatus.SUCCESS);
        sut.handleCacheUnsubscribeResponse(unsubscribed);

        // Assert - the re-registered cluster subscription is still known, so a third subscriber shares it
        var ingressAcks = new AtomicInteger();
        sut.subscribeToCache(cluster, sink(ingressAcks::incrementAndGet), sink(() -> { }), List.of(CACHE), null,
                SubscriptionMode.FULL, "client-3", "req-3", false);
        verify(rbPublisher, times(2)).sendCacheSubscribe(anyString(), anyList(), anyList(), anyList(), eq(false));
        assertEquals(1, ingressAcks.get(), "the third subscriber rides the live subscription and is acked at once");
    }
}
