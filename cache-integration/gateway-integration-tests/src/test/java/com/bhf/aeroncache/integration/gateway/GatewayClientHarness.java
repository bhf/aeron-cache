package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import com.bhf.aeroncache.utils.ClusterUtils;
import io.aeron.Aeron;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.SleepingMillisIdleStrategy;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Owns the client-side plumbing for the embedded gateway end-to-end tests: a dedicated media driver, an
 * Aeron client, a {@link GatewayClient} driven on its own agent thread, and a {@link RecordingListener}
 * capturing callbacks for assertions. Each instance behaves like an independent client process, so tests
 * that need several concurrent clients simply stand up several harnesses.
 * <p>
 * The harness deliberately does <em>not</em> start the backend or the gateway. Callers stand those up
 * first (so the gateway's request/response endpoints are already bound) and then call {@link #start()} to
 * connect a client to {@link #REQUEST_ENDPOINT}/{@link #RESPONSE_CONTROL_ENDPOINT}. The configured term
 * length is applied to the client's media driver so request publications can carry large messages (e.g.
 * big bulk-operation batches), matching the cluster, ephemeral cache and gateway drivers.
 * <p>
 * Beyond lifecycle, the harness carries the small vocabulary of {@code await*}/{@code streamed}/
 * {@code fetchEntries} assertions shared by every gateway e2e test, so those live in one place rather than
 * being copied per test class.
 */
final class GatewayClientHarness {

    static final String REQUEST_ENDPOINT = "localhost:7075";
    static final String RESPONSE_CONTROL_ENDPOINT = "localhost:7076";
    static final int REQUEST_STREAM_ID = 100;
    static final int RESPONSE_STREAM_ID = 101;

    static final long TTL_NONE = 0L;
    static final long TTL_SCHEDULED = 60_000L;

    final String name;

    private MediaDriver mediaDriver;
    private Aeron aeron;
    private AgentRunner runner;

    GatewayClient client;
    RecordingListener listener;

    GatewayClientHarness() {
        this("client");
    }

    GatewayClientHarness(String name) {
        this.name = name;
    }

    /**
     * Stands up this client's dedicated media driver and Aeron client, wires a {@link GatewayClient} to a
     * fresh {@link RecordingListener}, starts the client's agent thread and blocks until the request and
     * response channels are connected.
     */
    void start() throws Exception {
        var aeronDir = Files.createTempDirectory("gw-" + name + "-aeron").toString();
        mediaDriver = MediaDriver.launchEmbedded(ClusterUtils.applyConfiguredTermLength(new MediaDriver.Context()
                .aeronDirectoryName(aeronDir)
                .threadingMode(ThreadingMode.SHARED)
                .dirDeleteOnStart(true)
                .dirDeleteOnShutdown(true)));
        aeron = Aeron.connect(new Aeron.Context()
                .aeronDirectoryName(mediaDriver.aeronDirectoryName()));

        listener = new RecordingListener();
        client = new GatewayClient(aeron, REQUEST_ENDPOINT, REQUEST_STREAM_ID,
                RESPONSE_CONTROL_ENDPOINT, RESPONSE_STREAM_ID, listener);
        runner = new AgentRunner(new SleepingMillisIdleStrategy(1), Throwable::printStackTrace, null, client);
        AgentRunner.startOnThread(runner);

        awaitConnected();
    }

    /**
     * The gateway creates a client's response publication lazily, on receipt of that client's first request
     * frame. So the response subscription (and hence {@code isConnected()}) cannot come up until we send
     * something. Repeatedly send a harmless probe until both request and response channels connect.
     */
    void awaitConnected() {
        await().atMost(120, SECONDS).pollInterval(250, MILLISECONDS).until(() -> {
            client.getStats("connection-warmup-" + name);
            return client.isConnected();
        });
    }

    void stop() {
        CloseHelper.quietClose(runner);
        CloseHelper.quietClose(aeron);
        CloseHelper.quietClose(mediaDriver);
    }

    void awaitCommandSuccess(String correlationId) {
        await().atMost(30, SECONDS).until(() -> listener.commandResponses.containsKey(correlationId));
        assertEquals(OperationStatus.SUCCESS, listener.commandResponses.get(correlationId).status(),
                name + " command " + correlationId + " did not succeed");
    }

    /** Blocks until the subscription for the given correlation id is confirmed live by a subscribe ack. */
    void awaitSubscribeAck(String correlationId) {
        await().atMost(30, SECONDS).until(() -> listener.subscribeAcks.containsKey(correlationId));
        assertEquals(OperationStatus.SUCCESS, listener.subscribeAcks.get(correlationId).status(),
                name + " subscription " + correlationId + " was not acknowledged");
    }

    /** Blocks until the end-of-batch frame for a streamed entries response has landed. */
    void awaitEntries(String correlationId) {
        await().atMost(30, SECONDS).until(() -> listener.entriesComplete.containsKey(correlationId));
    }

    /** Blocks until the end-of-batch frame for a streamed stats response has landed. */
    void awaitStats(String correlationId) {
        await().atMost(30, SECONDS).until(() -> listener.statsComplete.containsKey(correlationId));
    }

    /** True once an ADD_ITEM stream update carrying the given key/value for the cache has arrived. */
    boolean hydrated(String cacheId, String key, String value) {
        return listener.streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals(key)
                        && u.value().equals(value));
    }

    /** True once a stream update of the given type carrying the key for the cache has arrived. */
    boolean streamed(UpdateEventType eventType, String cacheId, String key) {
        return listener.streamUpdates.stream()
                .anyMatch(u -> u.eventType() == eventType
                        && u.cacheId().equals(cacheId)
                        && key.equals(u.key()));
    }

    /** True once a cache-wide stream update of the given type (no key) has arrived for the cache. */
    boolean streamedCacheEvent(UpdateEventType eventType, String cacheId) {
        return listener.streamUpdates.stream()
                .anyMatch(u -> u.eventType() == eventType && u.cacheId().equals(cacheId));
    }

    Optional<GatewayStat> statFor(String statsCorr, String cacheId) {
        return listener.statsAccumulated.getOrDefault(statsCorr, List.of()).stream()
                .filter(s -> s.cacheId().equals(cacheId))
                .findFirst();
    }

    /** Fetches the current entries for a cache and blocks until the end-of-batch frame lands. */
    Map<String, String> fetchEntries(String cacheId) {
        var getCorr = correlationId();
        client.getEntries(getCorr, cacheId);
        awaitEntries(getCorr);
        assertEquals(OperationStatus.SUCCESS, listener.entriesStatus.get(getCorr));
        return listener.entriesAccumulated.getOrDefault(getCorr, Map.of());
    }

    static String uniqueCache(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    static String correlationId() {
        return UUID.randomUUID().toString();
    }
}
