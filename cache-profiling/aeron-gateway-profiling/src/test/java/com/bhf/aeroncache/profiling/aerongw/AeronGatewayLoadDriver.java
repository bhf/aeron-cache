package com.bhf.aeroncache.profiling.aerongw;

import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.client.application.GatewayClientListener;
import com.bhf.aeroncache.gateway.client.model.GatewayBulkOpResult;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.client.model.GatewayTimer;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.load.InFlightWindow;
import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.gateway.MutationGateway;
import com.bhf.aeroncache.profiling.load.GatewayClientOps;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.profiling.load.PacedLoop;
import com.bhf.aeroncache.profiling.load.ResponseTally;
import com.bhf.aeroncache.profiling.load.SeedBarrier;
import io.aeron.Aeron;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * A lean, profiling-tuned binary Aeron load driver for the transport gateway. Each driving client is a pure
 * {@link GatewayClient} (SBE over Aeron, the same path the soaks use) that connects to the gateway child JVM over
 * the shared external media driver, then drives a steady, rate-paced mix of writes ({@code addEntry} with a
 * changing value) and reads ({@code getEntry}) so the gateway continuously exercises its ingress decode, backend
 * round-trips and near-cache reads. Unlike {@link MutationGateway} it does NOT host the gateway: the gateway under
 * profile is a separate process, so nothing here lands in its profile.
 * <p>
 * It can drive {@code clientCount} independent clients. They share one {@link Aeron} connection to the media driver
 * but each has its own request publication and response subscription ({@code control-mode=response}, so all clients
 * share the same gateway request/response endpoints), driven on its own agent thread. Caches are created once and
 * the requests are round-robined across the clients, so the target rate is the aggregate across all of them: raising
 * the client count isolates the cost of client/connection count at a fixed total request load.
 */
final class AeronGatewayLoadDriver implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(AeronGatewayLoadDriver.class);


    private static final String REQUEST_ENDPOINT = "localhost:7075";
    private static final String RESPONSE_CONTROL_ENDPOINT = "localhost:7076";
    private static final int REQUEST_STREAM_ID = 100;
    private static final int RESPONSE_STREAM_ID = 101;

    private final AtomicLong correlation = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong streamUpdates = new AtomicLong();
    private final ResponseTally tally = new ResponseTally();
    private InFlightWindow window;

    private Aeron aeron;
    private GatewayClient[] clients;
    private CommandResponseListener[] listeners;
    private AgentRunner[] runners;

    /** Connect a single binary client to the gateway over the shared media driver at {@code aeronDir}. */
    AeronGatewayLoadDriver connect(String aeronDir, long connectTimeoutSeconds) {
        return connect(aeronDir, connectTimeoutSeconds, 1);
    }

    /** Connect {@code clientCount} binary clients to the gateway over the shared media driver at {@code aeronDir}. */
    AeronGatewayLoadDriver connect(String aeronDir, long connectTimeoutSeconds, int clientCount) {
        var count = Math.max(1, clientCount);
        aeron = Aeron.connect(new Aeron.Context().aeronDirectoryName(aeronDir));
        clients = new GatewayClient[count];
        listeners = new CommandResponseListener[count];
        runners = new AgentRunner[count];
        for (int i = 0; i < count; i++) {
            listeners[i] = new CommandResponseListener();
            clients[i] = new GatewayClient(aeron, REQUEST_ENDPOINT, REQUEST_STREAM_ID,
                    RESPONSE_CONTROL_ENDPOINT, RESPONSE_STREAM_ID, listeners[i]);
            runners[i] = new AgentRunner(new SleepingMillisIdleStrategy(1), Throwable::printStackTrace, null, clients[i]);
            AgentRunner.startOnThread(runners[i]);
        }

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(connectTimeoutSeconds);
        for (var client : clients) {
            while (!client.isConnected()) {
                client.getStats(next());
                LockSupport.parkNanos(100_000_000L);
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Load driver clients not all connected within "
                            + connectTimeoutSeconds + "s");
                }
            }
        }
        log.info("Aeron gateway load driver connected with {} client(s)", count);
        return this;
    }

    /** Create {@code cacheCount} caches on the first client, blocking on each acknowledgement so the drive phase has real caches. */
    void setupCaches(int cacheCount, long timeoutSeconds) {
        setupCaches(cacheCount, timeoutSeconds, false);
    }

    /** As {@link #setupCaches(int, long)}, creating counter caches (same ids) when {@code counters} is set. */
    void setupCaches(int cacheCount, long timeoutSeconds, boolean counters) {
        var client = clients[0];
        var listener = listeners[0];
        // Re-enable capture so a second call (key-value then counter caches) still sees its acknowledgements.
        listener.capture = true;
        for (int i = 0; i < cacheCount; i++) {
            var corr = next();
            if (counters) {
                client.createCounterCache(corr, cacheId(i));
            } else {
                client.createCache(corr, cacheId(i));
            }
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (listener.responses.remove(corr) == null) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Timed out creating cache " + cacheId(i));
                }
                LockSupport.parkNanos(5_000_000L);
            }
        }
        // Stop retaining command responses so the steady write load does not accumulate them.
        for (var l : listeners) {
            l.capture = false;
            l.responses.clear();
        }
    }

    /**
     * Open the {@code fanout} subscriptions over {@code cacheCount} caches on every client, so each write fans out
     * through the gateway to all of them, and block until every client's subscriptions are acknowledged. Snapshots
     * are off (the caches are freshly created). Unacknowledged groups are re-sent every 2s while waiting.
     */
    void subscribeAll(int cacheCount, FanoutSpec fanout, long timeoutSeconds) {
        var cacheIds = new ArrayList<String>();
        for (int i = 0; i < cacheCount; i++) {
            cacheIds.add(cacheId(i));
        }
        var groups = fanout.groups(cacheIds);
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        for (int c = 0; c < clients.length; c++) {
            var client = clients[c];
            var listener = listeners[c];
            groups.forEach(group -> subscribe(client, group, fanout));
            var lastSend = System.nanoTime();
            while (listener.ackedCaches.size() < cacheCount) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Client " + c + ": only " + listener.ackedCaches.size() + " of "
                            + cacheCount + " caches' subscriptions acknowledged within " + timeoutSeconds + "s");
                }
                if (System.nanoTime() - lastSend > TimeUnit.SECONDS.toNanos(2)) {
                    for (var group : groups) {
                        if (!listener.ackedCaches.containsAll(group.cacheIds())) {
                            subscribe(client, group, fanout);
                        }
                    }
                    lastSend = System.nanoTime();
                }
                LockSupport.parkNanos(5_000_000L);
            }
        }
        log.info("Opened {} {} {} {} subscriptions on each of {} clients", groups.size(),
                fanout.counters() ? "counter" : "cache", fanout.selector(), fanout.modeName(), clients.length);
    }

    private void subscribe(GatewayClient client, FanoutSpec.Group group, FanoutSpec fanout) {
        offer(() -> client.subscribe(next(), group.cacheIds(), group.keys(), fanout.patch(), false, fanout.counters()));
    }

    /**
     * The (client, cache) subscriptions that observed no streaming update across the run, as {@code client/cacheId}:
     * a fan-out health check, since under write-driven load every subscribed cache must receive pushes on every
     * client.
     */
    List<String> silentSubscriptions(int cacheCount) {
        var silent = new ArrayList<String>();
        for (int c = 0; c < listeners.length; c++) {
            for (int i = 0; i < cacheCount; i++) {
                var count = listeners[c].updatesPerCache.get(cacheId(i));
                if (count == null || count.get() == 0) {
                    silent.add(c + "/" + cacheId(i));
                }
            }
        }
        return silent;
    }

    /** Total streaming updates observed across every client. */
    long totalStreamUpdates() {
        return streamUpdates.get();
    }

    /**
     * Drive a rate-paced read/write mix for {@code seconds}. {@code readRatio} is the fraction of requests that
     * are reads ({@code getEntry}); the rest are writes ({@code addEntry}) of a changing value so overwrites are
     * real changes. Requests are round-robined across the clients so {@code ratePerSecond} is the aggregate target.
     * Returns the number of requests issued.
     */
    long drive(long seconds, int cacheCount, int keySpace, int valueSizeBytes, int ratePerSecond, double readRatio) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        var completedAtStart = completed.get();
        long next = start;
        long issued = 0;
        while (System.nanoTime() < deadline) {
            var client = clients[(int) (issued % clients.length)];
            var cacheId = cacheId((int) (issued % cacheCount));
            var key = "k" + (issued % keySpace);
            if (ThreadLocalRandom.current().nextDouble() < readRatio) {
                offer(() -> client.getEntry(next(), cacheId, key));
            } else {
                var value = value(valueSizeBytes, issued);
                offer(() -> client.addEntry(next(), cacheId, key, value, 0L));
            }
            issued++;
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
        log.info("Issued {} requests in {}s ({}/s target, readRatio {}) across {} clients; {} responses observed",
                issued, seconds, ratePerSecond, readRatio, clients.length, completed.get() - completedAtStart);
        return issued;
    }

    /**
     * Running schedule position, carried across drive windows (warm-up then capture) so the per-key lifecycle
     * continues where it left off instead of restarting mid-wave.
     */
    private long scheduleSeq;

    /**
     * After a scheduled capture, wait until every scheduled request has been answered so the target is idle
     * before teardown.
     */
    void drainSchedule() {
        if (window != null) {
            window.drain();
        }
    }

    /**
     * Drive the scenario's single-key schedule ({@link KeyOpSchedule}) for {@code seconds}, round-robined across
     * the clients, recording every response status into {@link #tally()}. Returns the number of requests issued.
     */
    long driveSchedule(long seconds, ProfileScenario scenario) {
        var schedule = new KeyOpSchedule(scenario);
        var completedAtStart = completed.get();
        // One window for the driver's lifetime (seed, warm-up and capture alike), so its outstanding count stays
        // exact across calls and a drain really leaves nothing queued.
        if (window == null) {
            window = new InFlightWindow(scenario.workload() + " schedule", completed::get);
        }
        java.util.function.LongConsumer issue = seq -> {
            if (schedule.op(seq).expectsAnswer()) {
                window.acquire();
            }
            var client = clients[schedule.connectionIndex(seq, clients.length)];
            var corr = next();
            offer(() -> GatewayClientOps.issue(client, schedule, seq, corr, AeronGatewayLoadDriver::cacheId,
                    scenario.valueSizeBytes()));
        };
        // A seed (e.g. COUNTER_POINT's counter creates) is issued in full before anything else, so no get or
        // increment can reach a counter that does not exist yet, however short the first window is.
        if (scheduleSeq < schedule.seedOps()) {
            var seedTarget = completed.get() + (schedule.seedOps() - scheduleSeq);
            PacedLoop.runRange(scheduleSeq, schedule.seedOps(), scenario.seedRatePerSecond(), issue);
            SeedBarrier.await(completed::get, seedTarget, SeedBarrier.timeoutSeconds(schedule.seedOps(), scenario.seedRatePerSecond()),
                    scenario.workload() + " seed");
            log.info("Seeded {} {} operations before driving", schedule.seedOps() - scheduleSeq, scenario.workload());
            scheduleSeq = schedule.seedOps();
        }
        var seqBase = scheduleSeq;
        var issued = PacedLoop.run(seconds, scenario.ratePerSecond(), n -> issue.accept(seqBase + n));
        scheduleSeq += issued;
        window.logThrottling();
        log.info("Issued {} {} requests in {}s ({}/s target) across {} clients; {} responses, {} stream updates observed",
                issued, scenario.workload(), seconds, scenario.ratePerSecond(), clients.length,
                completed.get() - completedAtStart, streamUpdates.get());
        return issued;
    }

    /** Response statuses recorded while {@link ResponseTally#start() started}. */
    ResponseTally tally() {
        return tally;
    }

    /** Best-effort offer: a few retries absorb transient backpressure without blocking the target rate. */
    private void offer(java.util.function.LongSupplier op) {
        for (int attempt = 0; attempt < 8; attempt++) {
            if (op.getAsLong() >= 0) {
                return;
            }
            LockSupport.parkNanos(1_000_000L);
        }
    }

    private static String value(int valueSizeBytes, long sequence) {
        if (valueSizeBytes <= 0) {
            return "{\"v\":" + sequence + "}";
        }
        return "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + sequence + "}";
    }

    private String next() {
        return "l" + correlation.incrementAndGet();
    }

    private static String cacheId(int i) {
        return "profaeron-" + i;
    }

    @Override
    public void close() {
        if (runners != null) {
            for (var runner : runners) {
                CloseHelper.quietClose(runner);
            }
        }
        CloseHelper.quietClose(aeron);
    }

    /** Captures command-response statuses by correlation id during the create phase; counts responses as observed work. */
    private final class CommandResponseListener implements GatewayClientListener {

        private final Map<String, OperationStatus> responses = new ConcurrentHashMap<>();
        private final Map<String, String> bulkFailures = new ConcurrentHashMap<>();
        private final Set<String> ackedCaches = ConcurrentHashMap.newKeySet();
        private final Map<String, AtomicLong> updatesPerCache = new ConcurrentHashMap<>();
        private volatile boolean capture = true;

        @Override
        public void onCommandResponse(String correlationId, OperationStatus status, String cacheId, String key, String value) {
            completed.incrementAndGet();
            tally.record(String.valueOf(status));
            if (capture && correlationId != null) {
                responses.put(correlationId, status);
            }
        }

        @Override
        public void onEntries(String correlationId, OperationStatus status, String cacheId, Map<String, String> items, boolean endOfBatch, long hash) {
            if (endOfBatch) {
                completed.incrementAndGet();
                tally.record(String.valueOf(status));
            }
        }

        @Override
        public void onHash(String correlationId, OperationStatus status, String cacheId, long hash) {
            completed.incrementAndGet();
            tally.record(String.valueOf(status));
        }

        @Override
        public void onStats(String correlationId, OperationStatus status, List<GatewayStat> stats, boolean endOfBatch) {
            if (endOfBatch) {
                completed.incrementAndGet();
                tally.record(String.valueOf(status));
            }
        }

        @Override
        public void onTimers(String correlationId, OperationStatus status, List<GatewayTimer> timers, boolean endOfBatch) {
            if (endOfBatch) {
                completed.incrementAndGet();
                tally.record(String.valueOf(status));
            }
        }

        @Override
        public void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value) {
            streamUpdates.incrementAndGet();
            if (cacheId != null) {
                updatesPerCache.computeIfAbsent(cacheId, k -> new AtomicLong()).incrementAndGet();
            }
        }

        @Override
        public void onSubscribeAck(String correlationId, OperationStatus status, List<String> cacheIds) {
            if (cacheIds != null && status == OperationStatus.SUCCESS) {
                ackedCaches.addAll(cacheIds);
            }
            completed.incrementAndGet();
            tally.record(String.valueOf(status));
        }

        @Override
        public void onBulkResponse(String correlationId, List<GatewayBulkOpResult> results, boolean endOfBatch) {
            // A bulk request answers in one or more batches; it succeeds only if every operation in it did.
            for (var result : results) {
                if (result.status() != OperationStatus.SUCCESS && correlationId != null) {
                    bulkFailures.putIfAbsent(correlationId, String.valueOf(result.status()));
                }
            }
            if (endOfBatch) {
                completed.incrementAndGet();
                var failure = correlationId == null ? null : bulkFailures.remove(correlationId);
                tally.record(failure == null ? "SUCCESS" : failure);
            }
        }

        @Override
        public void onError(String correlationId, OperationStatus status, String message) {
            completed.incrementAndGet();
            tally.record(status == null ? "ERROR" : "ERROR:" + status);
        }
    }
}
