package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.GatewayRequestType;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.transport.TransportMedia;
import com.bhf.aeroncache.utils.ClusterUtils;
import io.aeron.Aeron;
import io.aeron.ExclusivePublication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import org.agrona.CloseHelper;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Session teardown over a real media driver, with the agent's duty cycle driven by the test thread. */
@DisplayName("Gateway ingress agent session teardown")
class GatewayIngressAgentSessionTeardownTest {

    private static final int REQUEST_STREAM_ID = 100;
    private static final int RESPONSE_STREAM_ID = 101;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final GatewayMetrics metrics = mock(GatewayMetrics.class);
    private final GatewaySubscriptionPublisher<?, ?, ?> cacheSubs = mock(GatewaySubscriptionPublisher.class);

    private MediaDriver driver;
    private Aeron aeron;
    private GatewayIngressAgent agent;
    private Subscription responses;
    private ExclusivePublication client;

    @BeforeEach
    void setUp() {
        driver = ClusterUtils.launchEmbeddedMediaDriver();
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName()));
        agent = new GatewayIngressAgent(aeron, TransportMedia.IPC, null, null, REQUEST_STREAM_ID, RESPONSE_STREAM_ID,
                mock(AeronCache.class), cacheSubs, mock(GatewaySubscriptionPublisher.class), null, null,
                new GatewayResponseWriter(), metrics);
        agent.onClusterConnectionChanged(true);
        responses = aeron.addSubscription(TransportMedia.IPC.responseChannel(null).build(), RESPONSE_STREAM_ID);
        client = aeron.addExclusivePublication(TransportMedia.IPC.requestPublication(null)
                .responseCorrelationId(responses.registrationId()).build(), REQUEST_STREAM_ID);
    }

    @AfterEach
    void tearDown() {
        agent.onClose();
        CloseHelper.quietCloseAll(client, responses, aeron, driver);
    }

    @Test
    @DisplayName("frees the reassembly buffer of a session that sent a fragmented request")
    void freesReassemblyBufferOnDisconnect() {
        // Arrange: a request that needs reassembly
        final int sessionId = client.sessionId();
        final int length = client.maxPayloadLength() * 3;
        sendUnknownRequest(length);

        // Act
        client.close();
        runUntil(this::sessionTornDown);

        // Assert
        assertFalse(agent.fragmentAssembler.freeSessionBuffer(sessionId), "the session's buffer should already be freed");
    }

    @Test
    @DisplayName("holds a reassembly buffer while the session is connected")
    void holdsReassemblyBufferWhileConnected() {
        // Arrange
        final int sessionId = client.sessionId();

        // Act
        sendUnknownRequest(client.maxPayloadLength() * 3);

        // Assert
        assertTrue(agent.fragmentAssembler.freeSessionBuffer(sessionId));
    }

    @Test
    @DisplayName("counts a session as disconnected once when the backend is lost before the client leaves")
    void countsDisconnectOnceAfterBackendLoss() {
        // Arrange
        sendUnknownRequest(64);

        // Act: the backend goes, dropping the session, and only then does the client leave
        agent.onClusterConnectionChanged(false);
        agent.doWork();
        verify(cacheSubs).handleClosed(any(), anyString(), anyString());
        verify(metrics, times(0)).onSessionDisconnected();
        client.close();
        runUntil(() -> closedCalls() == 2);

        // Assert
        verify(metrics, times(1)).onSessionConnected();
        verify(metrics, times(1)).onSessionDisconnected();
    }

    @Test
    @DisplayName("drops sessions when the backend is lost and restored within one duty cycle")
    void dropsSessionsWhenBackendIsLostAndRestoredBetweenDutyCycles() {
        // Arrange
        sendUnknownRequest(64);

        // Act
        agent.onClusterConnectionChanged(false);
        agent.onClusterConnectionChanged(true);
        agent.doWork();
        agent.doWork();

        // Assert
        verify(cacheSubs, times(1)).handleClosed(any(), anyString(), anyString());
    }

    /** Send a zeroed request, whose template id matches no gateway message, and wait for the agent to receive it. */
    private void sendUnknownRequest(int length) {
        final UnsafeBuffer request = new UnsafeBuffer(new byte[length]);
        runUntil(() -> client.offer(request, 0, length) > 0);
        runUntil(() -> mockingDetails(metrics).getInvocations().stream()
                .anyMatch(call -> call.getMethod().getName().equals("onRequest")));
        verify(metrics).onRequest(GatewayRequestType.UNKNOWN);
    }

    private boolean sessionTornDown() {
        return closedCalls() > 0;
    }

    private long closedCalls() {
        return mockingDetails(cacheSubs).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("handleClosed")).count();
    }

    private void runUntil(BooleanSupplier condition) {
        await().atMost(TIMEOUT).pollInSameThread().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(1))
                .until(() -> {
                    agent.doWork();
                    return condition.getAsBoolean();
                });
    }
}
