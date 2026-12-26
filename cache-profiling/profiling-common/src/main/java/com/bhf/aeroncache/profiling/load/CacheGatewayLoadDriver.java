package com.bhf.aeroncache.profiling.load;

import com.bhf.aeroncache.gateway.application.GatewayApplication;
import com.bhf.aeroncache.gateway.client.application.GatewayClient;
import com.bhf.aeroncache.gateway.client.application.GatewayClientListener;
import com.bhf.aeroncache.gateway.client.model.GatewayBulkOpResult;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.client.model.GatewayTimer;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.ProfileScenario;
import io.aeron.Aeron;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.agrona.concurrent.SleepingMillisIdleStrategy;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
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
 * The load generator for the backend-cache profiles. It hosts, in the (unprofiled) orchestrator, an SBE
 * {@link GatewayApplication} and a binary Aeron {@link GatewayClient} that drives a steady read/write mix
 * through the gateway into the backend cache under profile - exactly the path the soaks use. Everything here
 * (the gateway, its agent thread, the binary client) runs in the orchestrator and attaches to the shared
 * external media driver, so none of it lands in the cache child's profile; only the cache's own request
 * handling (ingress decode, map apply, subscription/egress) is captured.
 * <p>
 * The gateway's near cache is deliberately left <em>off</em>: with it on, reads would be served locally and
 * never reach the backend, under-representing the cache's read path. With it off, every read and write round
 * trips to the cache child, which is the component being profiled.
 * <p>
 * Shared by the steady-state {@code backend-cache-profiling} harness and the {@code snapshot-profiling}
 * harness, which reuses the connect/create/write path to seed cache state before snapshotting it.
 */
public final class CacheGatewayLoadDriver implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(CacheGatewayLoadDriver.class);


    private static final int GATEWAY_HEALTH_PORT = 7073;
    private static final String REQUEST_ENDPOINT = "localhost:7075";
    private static final String RESPONSE_CONTROL_ENDPOINT = "localhost:7076";
    private static final int REQUEST_STREAM_ID = 100;
    private static final int RESPONSE_STREAM_ID = 101;

    private final CommandResponseListener listener = new CommandResponseListener();
    private final AtomicLong correlation = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    // Stream updates count as observed work but are not answers to a request, so the in-flight window excludes them.
    private final AtomicLong streamUpdates = new AtomicLong();
    private final ResponseTally tally = new ResponseTally();
    private InFlightWindow window;

    private Aeron aeron;
    private GatewayClient client;
    private AgentRunner runner;

    /**
     * Start the in-orchestrator gateway against the backend cache child, wait until it reports the backend
     * connected (its HTTP readiness endpoint), then connect the binary client to it over the shared media
     * driver at {@code aeronDir}.
     *
     * @param aeronDir              the shared external media driver directory.
     * @param clustered             whether the gateway connects to the cache in clustered (RAFT) mode.
     * @param connectTimeoutSeconds how long to wait for gateway readiness and client connection.
     */
    public CacheGatewayLoadDriver start(String aeronDir, boolean clustered, long connectTimeoutSeconds) {
        // Near cache off: force every read/write to reach the backend cache so the profile reflects its work.
        GatewayApplication.start(GATEWAY_HEALTH_PORT, clustered, false);
        awaitBackendReady(connectTimeoutSeconds);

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
                throw new IllegalStateException("Load driver client not connected to gateway within "
                        + connectTimeoutSeconds + "s");
            }
        }
        log.info("Cache gateway load driver connected (clustered={})", clustered);
        return this;
    }

    /**
     * Poll the gateway's HTTP readiness endpoint until it reports the backend connected. This is the real
     * startup barrier for the clustered backend: the gateway only becomes ready once it has joined the cluster
     * child, so a create issued before then cannot be silently dropped as not-ready.
     * <p>
     * Re-usable after a backend bounce: the gateway's reconnecting cache flips readiness back once a restarted
     * node recovers, so the snapshot <em>load</em> profile waits on this to confirm {@code loadSnapshot}
     * finished and the node serves again.
     */
    public void awaitBackendReady(long timeoutSeconds) {
        var url = "http://localhost:" + GATEWAY_HEALTH_PORT + "/readiness/";
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            try {
                var conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
                conn.setConnectTimeout(1000);
                conn.setReadTimeout(1000);
                try {
                    if (conn.getResponseCode() == 200) {
                        log.info("Gateway reports backend connected");
                        return;
                    }
                } finally {
                    conn.disconnect();
                }
            } catch (IOException notReadyYet) {
                // health server not up yet, or backend not connected; keep polling
            }
            LockSupport.parkNanos(250_000_000L);
        }
        throw new IllegalStateException("Gateway not ready (backend not connected) within " + timeoutSeconds + "s");
    }

    /**
     * Create {@code cacheCount} caches, blocking on each acknowledgement so the drive phase has real caches.
     * Creates are re-sent while waiting so a transient drop during backend warm-up does not wedge setup; a
     * repeat create of an existing cache is acknowledged (already-exists), so re-sending is safe.
     */
    public void setupCaches(int cacheCount, long timeoutSeconds) {
        setupCaches(cacheCount, timeoutSeconds, false);
    }

    /**
     * As {@link #setupCaches(int, long)}, creating counter caches (under the same ids) instead of key-value caches
     * when {@code counters} is set, for the {@link com.bhf.aeroncache.profiling.Workload#COUNTERS} preset.
     */
    public void setupCaches(int cacheCount, long timeoutSeconds, boolean counters) {
        // Re-enable response capture so this is safe to call again after a backend bounce (a repeat create of an
        // existing cache is acknowledged already-exists), which the snapshot load profile uses as its post-
        // recovery serves check.
        listener.capture = true;
        for (int i = 0; i < cacheCount; i++) {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            var corr = next();
            create(corr, cacheId(i), counters);
            var lastSend = System.nanoTime();
            while (listener.responses.remove(corr) == null) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Timed out creating cache " + cacheId(i));
                }
                if (System.nanoTime() - lastSend > TimeUnit.SECONDS.toNanos(2)) {
                    corr = next();
                    create(corr, cacheId(i), counters);
                    lastSend = System.nanoTime();
                }
                LockSupport.parkNanos(5_000_000L);
            }
        }
        // Stop retaining command responses so the steady write load does not accumulate them.
        listener.capture = false;
        listener.responses.clear();
    }

    /**
     * Open one whole-cache subscription per cache in the given mode and block until every subscription is
     * acknowledged, so the subsequent write-driven load fans mutations out through the backend's subscription
     * path. With the gateway's near cache off, each gateway-side subscription registers the gateway's single
     * cluster session at the backend, so the cache child performs the real subscription dispatch (and, in patch
     * mode, the per-mutation merge-patch compute). Subscriptions are re-sent while waiting so a transient drop
     * during warm-up does not wedge setup; a repeat subscribe is acknowledged, so re-sending is safe.
     * <p>
     * Only one subscription per cache is opened: the Aeron gateway collapses to a single backend cluster session
     * and de-dupes upstream subscriptions per (cacheId, key, mode), so additional gateway-side subscribers would
     * not change what the backend does. Subscribing more here would profile gateway fan-out, not the backend's.
     *
     * @param cacheCount     the number of caches (matching {@link #setupCaches}) to subscribe to.
     * @param fanout         the subscriptions' shape: entity (key-value or counter caches), mode and selector.
     * @param timeoutSeconds how long to wait for every subscription to be acknowledged.
     */
    public void subscribeAll(int cacheCount, FanoutSpec fanout, long timeoutSeconds) {
        var cacheIds = new ArrayList<String>();
        for (int i = 0; i < cacheCount; i++) {
            cacheIds.add(cacheId(i));
        }
        var groups = fanout.groups(cacheIds);
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        groups.forEach(group -> subscribe(group, fanout));
        var lastSend = System.nanoTime();
        while (listener.ackedCaches.size() < cacheCount) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Only " + listener.ackedCaches.size() + " of " + cacheCount
                        + " caches' subscriptions acknowledged within " + timeoutSeconds + "s");
            }
            if (System.nanoTime() - lastSend > TimeUnit.SECONDS.toNanos(2)) {
                for (var group : groups) {
                    if (!listener.ackedCaches.containsAll(group.cacheIds())) {
                        subscribe(group, fanout);
                    }
                }
                lastSend = System.nanoTime();
            }
            LockSupport.parkNanos(5_000_000L);
        }
        log.info("Opened {} {} {} subscriptions over {} caches", groups.size(), fanout.selector(), fanout.modeName(),
                cacheCount);
    }

    /**
     * Send one subscription request. Snapshot is off since the caches are freshly created and empty, so no snapshot
     * work dominates the write-driven profile.
     */
    private void subscribe(FanoutSpec.Group group, FanoutSpec fanout) {
        offer(() -> client.subscribe(next(), group.cacheIds(), group.keys(), fanout.patch(), false, fanout.counters()));
    }

    /**
     * The subscribed caches that observed no streaming update across the run - a fan-out health check: under
     * write-driven load every subscribed cache must receive pushes, so a non-empty result means the backend's
     * subscription dispatch is not reaching the client.
     */
    public List<String> silentCaches(int cacheCount) {
        var silent = new ArrayList<String>();
        for (int i = 0; i < cacheCount; i++) {
            var count = listener.updatesPerCache.get(cacheId(i));
            if (count == null || count.get() == 0) {
                silent.add(cacheId(i));
            }
        }
        return silent;
    }

    /** Total streaming updates observed across all subscribed caches. */
    public long totalStreamUpdates() {
        long total = 0;
        for (var count : listener.updatesPerCache.values()) {
            total += count.get();
        }
        return total;
    }

    /**
     * Drive a rate-paced read/write mix for {@code seconds}. {@code readRatio} is the fraction of requests that
     * are reads ({@code getEntry}); the rest are writes ({@code addEntry}) of a changing value so overwrites are
     * real changes. Returns the number of requests issued.
     */
    public long drive(long seconds, int cacheCount, int keySpace, int valueSizeBytes, int ratePerSecond, double readRatio) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        var completedAtStart = completed.get();
        long next = start;
        long issued = 0;
        while (System.nanoTime() < deadline) {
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
        log.info("Issued {} requests in {}s ({}/s target, readRatio {}); {} responses observed",
                issued, seconds, ratePerSecond, readRatio, completed.get() - completedAtStart);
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
    public void drainSchedule() {
        if (window != null) {
            window.drain();
        }
    }

    /**
     * Drive the scenario's single-key schedule ({@link KeyOpSchedule}) for {@code seconds}, recording every
     * response status into {@link #tally()} so the caller can prove the operations succeeded. Returns the number
     * of requests issued.
     */
    public long driveSchedule(long seconds, ProfileScenario scenario) {
        var schedule = new KeyOpSchedule(scenario);
        var completedAtStart = completed.get();
        // One window for the driver's lifetime (seed, warm-up and capture alike), so its outstanding count stays
        // exact across calls and a drain really leaves nothing queued.
        if (window == null) {
            window = new InFlightWindow(scenario.workload() + " schedule", () -> completed.get() - streamUpdates.get());
        }
        java.util.function.LongConsumer issue = seq -> {
            if (schedule.op(seq).expectsAnswer()) {
                window.acquire();
            }
            var corr = next();
            offer(() -> GatewayClientOps.issue(client, schedule, seq, corr, CacheGatewayLoadDriver::cacheId,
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
        log.info("Issued {} {} requests in {}s ({}/s target); {} responses observed", issued, scenario.workload(),
                seconds, scenario.ratePerSecond(), completed.get() - completedAtStart);
        return issued;
    }

    /**
     * Prove the {@link com.bhf.aeroncache.profiling.Workload#TTL} / {@link com.bhf.aeroncache.profiling.Workload#COUNTER_TTL}
     * timers really fired, not just that they were
     * scheduled and cancelled. Call after the profiler has stopped: it first finishes the schedule up to the end
     * of the next expiring-add wave (so every slot's last operation is the short-TTL add, whatever point the
     * capture stopped at), waits out the TTL, then reads back every (cache, key) slot and requires each to be gone
     * ({@code UNKNOWN_KEY}). Reads reach the backend directly (the gateway's near cache is off), so this checks
     * the backend's timer service itself.
     */
    public void verifyTtlExpiry(ProfileScenario scenario, long timeoutSeconds) {
        var schedule = new KeyOpSchedule(scenario);
        var counters = scenario.workload().usesCounterCaches();
        var end = schedule.endOfNextWave(scheduleSeq,
                counters ? KeyOpSchedule.Op.COUNTER_ADD_EXPIRING : KeyOpSchedule.Op.ADD_EXPIRING);
        PacedLoop.runRange(scheduleSeq, end, scenario.ratePerSecond(), seq -> {
            var cacheId = cacheId(schedule.cacheIndex(seq));
            var corr = next();
            offer(() -> GatewayClientOps.issue(client, schedule, seq, corr, cacheId, scenario.valueSizeBytes()));
        });
        log.info("TTL expiry check: finished the schedule from {} to {} so every slot ends on an expiring add",
                scheduleSeq, end);
        scheduleSeq = end;

        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(scenario.ttlMillis() + 2_000));
        listener.responses.clear();
        listener.capture = true;
        var reads = new ArrayList<String>();
        for (long slot = 0; slot < schedule.slots(); slot++) {
            var corr = next();
            var cacheId = cacheId((int) (slot % scenario.cacheCount()));
            var key = "k" + (slot / scenario.cacheCount());
            reads.add(corr);
            offer(() -> counters ? client.getCounterEntry(corr, cacheId, key) : client.getEntry(corr, cacheId, key));
        }
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!listener.responses.keySet().containsAll(reads)) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("TTL expiry check: " + listener.responses.size() + " of "
                        + reads.size() + " reads answered within " + timeoutSeconds + "s");
            }
            LockSupport.parkNanos(10_000_000L);
        }
        long present = reads.stream().filter(c -> listener.responses.get(c) != OperationStatus.UNKNOWN_KEY).count();
        listener.capture = false;
        listener.responses.clear();
        log.info("TTL expiry check: {} slots read, {} expired, {} still present", reads.size(),
                reads.size() - present, present);
        if (present > 0) {
            throw new IllegalStateException("TTL timers did not fire: " + present + " of " + reads.size()
                    + " entries are still present " + scenario.ttlMillis() + "ms + 2s after their expiring add");
        }
    }

    /** Response statuses recorded while {@link ResponseTally#start() started}. */
    public ResponseTally tally() {
        return tally;
    }

    /**
     * Write {@code keySpace} distinct keys into every one of {@code cacheCount} caches, blocking until the
     * whole fill round-trips, so a subsequent snapshot has real state to serialize. Unlike {@link #drive} this
     * is a one-shot bounded fill (not rate-paced), used to seed the snapshot profiles. Returns the number of
     * entries written ({@code cacheCount * keySpace}).
     */
    public long seedEntries(int cacheCount, int keySpace, int valueSizeBytes, long timeoutSeconds) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        var target = completed.get() + (long) cacheCount * keySpace;
        long written = 0;
        for (int c = 0; c < cacheCount; c++) {
            var cacheId = cacheId(c);
            for (int k = 0; k < keySpace; k++) {
                var value = value(valueSizeBytes, written);
                var key = "k" + k;
                offer(() -> client.addEntry(next(), cacheId, key, value, 0L));
                written++;
            }
        }
        // Wait for the backend to acknowledge the whole fill so the state is in the map before any snapshot.
        while (completed.get() < target) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Seed fill did not complete within " + timeoutSeconds
                        + "s (" + completed.get() + " of " + target + " responses)");
            }
            LockSupport.parkNanos(10_000_000L);
        }
        log.info("Seeded {} entries ({} caches x {} keys, {}B values)", written, cacheCount, keySpace, valueSizeBytes);
        return written;
    }

    private void create(String correlationId, String cacheId, boolean counters) {
        if (counters) {
            client.createCounterCache(correlationId, cacheId);
        } else {
            client.createCache(correlationId, cacheId);
        }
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
        return "profcache-" + i;
    }

    @Override
    public void close() {
        CloseHelper.quietClose(runner);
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
        public void onSubscribeAck(String correlationId, OperationStatus status, List<String> cacheIds) {
            if (cacheIds != null) {
                ackedCaches.addAll(cacheIds);
            }
            completed.incrementAndGet();
            tally.record(String.valueOf(status));
        }

        @Override
        public void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value) {
            streamUpdates.incrementAndGet();
            completed.incrementAndGet();
            updatesPerCache.computeIfAbsent(cacheId, k -> new AtomicLong()).incrementAndGet();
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
