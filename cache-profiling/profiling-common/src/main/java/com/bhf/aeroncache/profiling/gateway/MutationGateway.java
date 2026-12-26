package com.bhf.aeroncache.profiling.gateway;

import com.bhf.aeroncache.gateway.application.GatewayApplication;
import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.client.application.GatewayClientListener;
import com.bhf.aeroncache.profiling.load.GatewayClientOps;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import io.aeron.Aeron;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * The mutation path for the streaming gateways. A streaming WS/SSE gateway is read-only, so something else has
 * to apply the writes that produce the updates it streams. This hosts, in the (unprofiled) orchestrator, an SBE
 * {@link GatewayApplication} and a binary Aeron {@link GatewayClient} that drives mutations through it into the
 * backend - exactly the path the streaming soaks use. It attaches to the shared external media driver, so none
 * of this lands in the streaming gateway's profile.
 */
public final class MutationGateway implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(MutationGateway.class);

    private static final String REQUEST_ENDPOINT = "localhost:7075";
    private static final String RESPONSE_CONTROL_ENDPOINT = "localhost:7076";
    private static final int REQUEST_STREAM_ID = 100;
    private static final int RESPONSE_STREAM_ID = 101;

    private final CommandResponseListener listener = new CommandResponseListener();
    private final AtomicLong correlation = new AtomicLong();

    private Aeron aeron;
    private GatewayClient client;
    private AgentRunner runner;

    /** Start the SBE gateway and connect the binary client to it over the shared media driver at {@code aeronDir}. */
    public void start(String aeronDir, long connectTimeoutSeconds) {
        GatewayApplication.start(0);
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(aeronDir));
        client = new GatewayClient(aeron, REQUEST_ENDPOINT, REQUEST_STREAM_ID,
                RESPONSE_CONTROL_ENDPOINT, RESPONSE_STREAM_ID, listener);
        runner = new AgentRunner(new SleepingMillisIdleStrategy(1), Throwable::printStackTrace, null, client);
        AgentRunner.startOnThread(runner);

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(connectTimeoutSeconds);
        while (!client.isConnected()) {
            client.getStats(next());
            LockSupport.parkNanos(100_000_000L);
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Mutation gateway client not connected within "
                        + connectTimeoutSeconds + "s");
            }
        }
        log.info("Mutation gateway connected");
    }

    /** Create a cache and block until the gateway acknowledges it (SUCCESS or already-exists). */
    public void createCache(String cacheId, long timeoutSeconds) {
        create(cacheId, timeoutSeconds, false);
    }

    /** Create a counter cache and block until the gateway acknowledges it (SUCCESS or already-exists). */
    public void createCounterCache(String cacheId, long timeoutSeconds) {
        create(cacheId, timeoutSeconds, true);
    }

    private void create(String cacheId, long timeoutSeconds, boolean counters) {
        var corr = next();
        if (counters) {
            client.createCounterCache(corr, cacheId);
        } else {
            client.createCache(corr, cacheId);
        }
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            if (listener.responses.remove(corr) != null) {
                return;
            }
            LockSupport.parkNanos(5_000_000L);
        }
        throw new IllegalStateException("Timed out creating cache " + cacheId);
    }

    /** Stop retaining command responses once the create phase is done, so the steady write load does not accumulate them. */
    public void stopCapturing() {
        listener.capture = false;
        listener.responses.clear();
    }

    /** Best-effort paced write: a few retries absorb transient backpressure without blocking the rate. */
    public void addEntry(String cacheId, String key, String value) {
        for (int attempt = 0; attempt < 8; attempt++) {
            if (client.addEntry(next(), cacheId, key, value, 0L) >= 0) {
                return;
            }
            LockSupport.parkNanos(1_000_000L);
        }
    }

    /** Best-effort paced issue of the schedule's operation at {@code seq} against {@code cacheId}. */
    public void issue(KeyOpSchedule schedule, long seq, String cacheId, int valueSizeBytes) {
        var corr = next();
        for (int attempt = 0; attempt < 8; attempt++) {
            if (GatewayClientOps.issue(client, schedule, seq, corr, cacheId, valueSizeBytes) >= 0) {
                return;
            }
            LockSupport.parkNanos(1_000_000L);
        }
    }

    private String next() {
        return "m" + correlation.incrementAndGet();
    }

    @Override
    public void close() {
        CloseHelper.quietClose(runner);
        CloseHelper.quietClose(aeron);
    }

    /** Captures command-response statuses by correlation id during the create phase; ignores everything else. */
    private static final class CommandResponseListener implements GatewayClientListener {

        private final Map<String, OperationStatus> responses = new ConcurrentHashMap<>();
        private volatile boolean capture = true;

        @Override
        public void onCommandResponse(String correlationId, OperationStatus status, String cacheId, String key, String value) {
            if (capture && correlationId != null) {
                responses.put(correlationId, status);
            }
        }

        @Override
        public void onEntries(String correlationId, OperationStatus status, String cacheId, Map<String, String> items, boolean endOfBatch, long hash) {
        }

        @Override
        public void onStats(String correlationId, OperationStatus status, List<GatewayStat> stats, boolean endOfBatch) {
        }

        @Override
        public void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value) {
        }

        @Override
        public void onError(String correlationId, OperationStatus status, String message) {
        }
    }
}
