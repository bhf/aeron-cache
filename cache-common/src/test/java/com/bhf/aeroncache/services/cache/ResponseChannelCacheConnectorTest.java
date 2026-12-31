package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.AeronCache;
import io.aeron.Aeron;
import io.aeron.ChannelUriStringBuilder;
import io.aeron.Image;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.CloseHelper;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Connection state reporting over a real media driver, against a minimal stand-in for the ephemeral cache. */
@DisplayName("Response channel cache connector")
@Timeout(60)
class ResponseChannelCacheConnectorTest {

    private static final String REQUEST_ENDPOINT = "localhost:18075";
    private static final String RESPONSE_CONTROL_ENDPOINT = "localhost:18076";
    private static final int REQUEST_STREAM_ID = 200;
    private static final int RESPONSE_STREAM_ID = 201;

    private final List<Boolean> states = new CopyOnWriteArrayList<>();

    private MediaDriver driver;
    private Aeron clientAeron;
    private Aeron serverAeron;
    private StubCache stubCache;

    @BeforeEach
    void setUp() {
        driver = MediaDriver.launchEmbedded(new MediaDriver.Context()
                .threadingMode(ThreadingMode.SHARED)
                .dirDeleteOnStart(true)
                .dirDeleteOnShutdown(true));
        clientAeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName()));
        serverAeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(driver.aeronDirectoryName()));
    }

    @AfterEach
    void tearDown() {
        CloseHelper.quietCloseAll(stubCache, clientAeron, serverAeron, driver);
    }

    @Test
    @DisplayName("reports nothing until the cache is reachable")
    void reportsNothingUntilConnected() throws InterruptedException {
        // Arrange + Act: connect with no cache running
        final AeronCache cache = connect();
        Thread.sleep(500);

        // Assert
        assertFalse(cache.isConnected());
        assertEquals(List.of(), states);

        // Act: the cache comes up
        stubCache = new StubCache();
        runUntil(() -> !states.isEmpty());

        // Assert
        assertEquals(List.of(true), states);
        assertTrue(cache.isConnected());
    }

    @Test
    @DisplayName("reports each loss and re-establishment once")
    void reportsLossAndReconnect() {
        // Arrange
        stubCache = new StubCache();
        connect();
        runUntil(() -> states.size() == 1);

        // Act: the cache goes away
        stubCache.close();
        runUntil(() -> states.size() == 2);

        // Assert
        assertEquals(List.of(true, false), states);

        // Act: the cache comes back
        stubCache = new StubCache();
        runUntil(() -> states.size() == 3);

        // Assert
        assertEquals(List.of(true, false, true), states);
    }

    @Test
    @DisplayName("reports a loss when only the response channel is dropped")
    void reportsLossOfResponseChannelAlone() {
        // Arrange
        stubCache = new StubCache();
        connect();
        runUntil(() -> states.size() == 1);

        // Act: the cache closes this client's session but keeps accepting requests
        stubCache.closeResponsePublication();
        runUntil(() -> states.size() == 3);

        // Assert
        assertEquals(List.of(true, false, true), states);
    }

    private AeronCache connect() {
        return ResponseChannelCacheConnector.connect(clientAeron, REQUEST_ENDPOINT, REQUEST_STREAM_ID,
                RESPONSE_CONTROL_ENDPOINT, RESPONSE_STREAM_ID, (buffer, offset, length, header) -> { },
                new SleepingMillisIdleStrategy(1), new SleepingMillisIdleStrategy(1), "connector-test", states::add);
    }

    private void runUntil(BooleanSupplier condition) {
        while (!condition.getAsBoolean()) {
            stubCache.poll();
            Thread.onSpinWait();
        }
    }

    /** Opens a response publication for each new request image, as the ephemeral cache does on a client's first frame. */
    private final class StubCache implements AutoCloseable {

        private final Subscription requests = serverAeron.addSubscription(new ChannelUriStringBuilder()
                .media("udp")
                .endpoint(REQUEST_ENDPOINT)
                .responseEndpoint(RESPONSE_CONTROL_ENDPOINT)
                .build(), REQUEST_STREAM_ID);
        private long imageCorrelationId = Aeron.NULL_VALUE;
        private Publication responses;

        private void poll() {
            if (requests.isClosed()) {
                return;
            }
            requests.poll((buffer, offset, length, header) -> {
                final long correlationId = ((Image) header.context()).correlationId();
                if (correlationId != imageCorrelationId) {
                    CloseHelper.close(responses);
                    imageCorrelationId = correlationId;
                    responses = serverAeron.addPublication(new ChannelUriStringBuilder()
                            .media("udp")
                            .controlMode("response")
                            .controlEndpoint(RESPONSE_CONTROL_ENDPOINT)
                            .responseCorrelationId(correlationId)
                            .build(), RESPONSE_STREAM_ID);
                }
            }, 10);
        }

        private void closeResponsePublication() {
            responses.close();
        }

        @Override
        public void close() {
            CloseHelper.quietCloseAll(responses, requests);
        }
    }
}
