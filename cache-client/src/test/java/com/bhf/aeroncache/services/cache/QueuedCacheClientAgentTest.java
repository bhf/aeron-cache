package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import org.agrona.concurrent.IdleStrategy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class QueuedCacheClientAgentTest {

    @Mock
    AeronCache cluster;
    @Mock
    InboundCacheRequestSource inboundRequestSource;
    @Mock
    ResponseRingBufferSource responseSource;
    @Mock
    IdleStrategy idleStrategy;

    @Test
    @HappyPath
    @DisplayName("Should drain inbound requests, poll egress and drain responses each cycle, in order")
    void shouldDrainInboundThenEgressThenResponses() {
        // Arrange
        var agent = new QueuedCacheClientAgent(cluster, inboundRequestSource, responseSource, idleStrategy,
                "test-agent", false, true);

        // Act
        agent.runSingleCycle();

        // Assert
        InOrder inOrder = inOrder(inboundRequestSource, cluster, responseSource, idleStrategy);
        inOrder.verify(inboundRequestSource).poll();
        inOrder.verify(cluster).pollEgress();
        inOrder.verify(responseSource).poll();
        inOrder.verify(idleStrategy).idle();
    }

    @Test
    @DisplayName("Should not poll egress when egress polling is disabled, but still drain responses")
    void shouldNotPollEgressWhenDisabled() {
        // Arrange
        var agent = new QueuedCacheClientAgent(cluster, inboundRequestSource, responseSource, idleStrategy,
                "test-agent", false, false);

        // Act
        agent.runSingleCycle();

        // Assert
        verify(inboundRequestSource).poll();
        verify(responseSource).poll();
        verify(cluster, org.mockito.Mockito.never()).pollEgress();
    }
}
