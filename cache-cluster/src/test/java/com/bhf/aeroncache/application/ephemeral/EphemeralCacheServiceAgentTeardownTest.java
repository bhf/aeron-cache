package com.bhf.aeroncache.application.ephemeral;

import com.bhf.aeroncache.services.cluster.SBEDecodingCacheClusterService;
import com.bhf.aeroncache.utils.ClusterUtils;
import io.aeron.Aeron;
import io.aeron.ChannelUriStringBuilder;
import io.aeron.ExclusivePublication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import org.agrona.CloseHelper;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.SocketException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

/** Session teardown over a real media driver, with the agent's duty cycle driven by the test thread. */
@DisplayName("Ephemeral cache agent session teardown")
class EphemeralCacheServiceAgentTeardownTest {

    private static final int REQUEST_STREAM_ID = 200;
    private static final int RESPONSE_STREAM_ID = 201;
    private static final long TIMEOUT_NS = TimeUnit.SECONDS.toNanos(30);

    private final SBEDecodingCacheClusterService<?, ?, ?> service = mock(SBEDecodingCacheClusterService.class);

    private MediaDriver driver;
    private Aeron aeron;
    private EphemeralCacheServiceAgent agent;
    private Subscription responses;
    private ExclusivePublication client;

    @BeforeEach
    void setUp() throws SocketException {
        final String requestEndpoint;
        final String responseControlEndpoint;
        try (var requestSocket = new DatagramSocket(); var responseSocket = new DatagramSocket()) {
            requestEndpoint = "localhost:" + requestSocket.getLocalPort();
            responseControlEndpoint = "localhost:" + responseSocket.getLocalPort();
        }
        driver = ClusterUtils.launchEmbeddedMediaDriver();
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName()));
        agent = new EphemeralCacheServiceAgent(aeron, service, mock(EphemeralTimerService.class), requestEndpoint,
                responseControlEndpoint, REQUEST_STREAM_ID, RESPONSE_STREAM_ID,
                new EphemeralSessionRegistry(aeron, responseControlEndpoint, RESPONSE_STREAM_ID));
        responses = aeron.addSubscription(new ChannelUriStringBuilder().media("udp").controlMode("response")
                .controlEndpoint(responseControlEndpoint).build(), RESPONSE_STREAM_ID);
        client = aeron.addExclusivePublication(new ChannelUriStringBuilder().media("udp").endpoint(requestEndpoint)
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
        sendFragmentedRequest();

        // Act
        client.close();
        runUntil(() -> serviceCalled("onSessionClose"));

        // Assert
        assertFalse(agent.fragmentAssembler.freeSessionBuffer(sessionId), "the session's buffer should already be freed");
    }

    @Test
    @DisplayName("holds a reassembly buffer while the session is connected")
    void holdsReassemblyBufferWhileConnected() {
        // Arrange
        final int sessionId = client.sessionId();

        // Act
        sendFragmentedRequest();

        // Assert
        assertTrue(agent.fragmentAssembler.freeSessionBuffer(sessionId));
    }

    private void sendFragmentedRequest() {
        final UnsafeBuffer request = new UnsafeBuffer(new byte[client.maxPayloadLength() * 3]);
        runUntil(() -> client.offer(request, 0, request.capacity()) > 0);
        runUntil(() -> serviceCalled("onSessionMessage"));
    }

    private boolean serviceCalled(String method) {
        return mockingDetails(service).getInvocations().stream()
                .anyMatch(call -> call.getMethod().getName().equals(method));
    }

    private void runUntil(BooleanSupplier condition) {
        final long deadline = System.nanoTime() + TIMEOUT_NS;
        while (true) {
            agent.doWork();
            if (condition.getAsBoolean()) {
                return;
            }
            if (System.nanoTime() - deadline > 0) {
                fail("Timed out");
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }
}
