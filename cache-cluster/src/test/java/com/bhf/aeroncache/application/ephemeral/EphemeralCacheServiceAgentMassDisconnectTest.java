package com.bhf.aeroncache.application.ephemeral;

import com.bhf.aeroncache.services.cluster.SBEDecodingCacheClusterService;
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

@DisplayName("Ephemeral cache agent mass disconnect")
class EphemeralCacheServiceAgentMassDisconnectTest {

    private static final int CLIENTS = 3000;

    @Test
    @DisplayName("tears down every session when many clients leave between two duty cycles")
    void tearsDownEverySession() {
        // Arrange
        var aeron = mock(Aeron.class);
        var registry = mock(EphemeralSessionRegistry.class);
        var unavailable = ArgumentCaptor.forClass(UnavailableImageHandler.class);
        when(aeron.addSubscription(anyString(), anyInt(), any(), unavailable.capture())).thenReturn(mock(Subscription.class));
        var agent = new EphemeralCacheServiceAgent(aeron, mock(SBEDecodingCacheClusterService.class),
                mock(EphemeralTimerService.class), "localhost:8075", "localhost:8076", 200, 201, registry);
        agent.doWork();

        // Act: the clients all leave while the agent is stalled, and then it runs again
        LongStream.range(0, CLIENTS).forEach(id -> unavailable.getValue().onUnavailableImage(image(id)));
        agent.doWork();

        // Assert
        var tornDown = ArgumentCaptor.forClass(Long.class);
        verify(registry, times(CLIENTS)).remove(tornDown.capture());
        assertEquals(LongStream.range(0, CLIENTS).boxed().toList(), tornDown.getAllValues());
    }

    private static Image image(long correlationId) {
        var image = mock(Image.class);
        when(image.correlationId()).thenReturn(correlationId);
        return image;
    }
}
