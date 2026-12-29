package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.transport.TransportMedia;
import io.aeron.Aeron;
import io.aeron.Image;
import io.aeron.Subscription;
import io.aeron.UnavailableImageHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Gateway ingress agent mass disconnect")
class GatewayIngressAgentMassDisconnectTest {

    private static final int CLIENTS = 3000;

    @Test
    @DisplayName("tears down every session when many clients leave between two duty cycles")
    void tearsDownEverySession() {
        // Arrange
        var aeron = mock(Aeron.class);
        var cacheSubs = mock(GatewaySubscriptionPublisher.class);
        var unavailable = ArgumentCaptor.forClass(UnavailableImageHandler.class);
        when(aeron.addSubscription(anyString(), anyInt(), any(), unavailable.capture())).thenReturn(mock(Subscription.class));
        var agent = new GatewayIngressAgent(aeron, TransportMedia.IPC, null, null, 100, 101, mock(AeronCache.class),
                cacheSubs, mock(GatewaySubscriptionPublisher.class), null, null, new GatewayResponseWriter(),
                mock(GatewayMetrics.class));
        agent.doWork();

        // Act: the clients all leave while the agent is stalled, and then it runs again
        LongStream.range(0, CLIENTS).forEach(id -> unavailable.getValue().onUnavailableImage(image(id)));
        agent.doWork();

        // Assert
        var tornDown = ArgumentCaptor.forClass(String.class);
        verify(cacheSubs, times(CLIENTS)).handleClosed(any(), anyString(), tornDown.capture());
        assertEquals(LongStream.range(0, CLIENTS).mapToObj(Long::toString).toList(), tornDown.getAllValues());
    }

    private static Image image(long correlationId) {
        var image = mock(Image.class);
        when(image.correlationId()).thenReturn(correlationId);
        return image;
    }
}
