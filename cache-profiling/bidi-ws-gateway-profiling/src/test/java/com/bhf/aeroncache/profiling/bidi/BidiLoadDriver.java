package com.bhf.aeroncache.profiling.bidi;

import com.bhf.aeroncache.profiling.FanoutSpec;
import com.bhf.aeroncache.profiling.load.InFlightWindow;
import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.profiling.load.PacedLoop;
import com.bhf.aeroncache.profiling.load.ResponseTally;
import com.bhf.aeroncache.profiling.load.SeedBarrier;
import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.WsOp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A lean, profiling-tuned bidi websocket load driver: it stands up a set of caches with patch subscriptions
 * and then drives a steady stream of single-key writes so the gateway continuously encodes commands, streams
 * updates and regenerates near-cache patches. Unlike the soak client it keeps no expectation model and does
 * not verify correctness - it only generates representative load. It runs entirely in the (unprofiled)
 * orchestrator, so its own cost never enters the gateway's profile.
 * <p>
 * It can drive {@code clientCount} independent websocket connections. Each is a full bidi client: it opens a
 * patch subscription on every cache and shares the write load, so every write fans out to all {@code N}
 * subscribed connections. The target rate is the aggregate across all connections (writes are round-robined),
 * so raising the client count isolates the cost of connection/fan-out count at a fixed total write load.
 */
final class BidiLoadDriver implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(BidiLoadDriver.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long IDLE_PARK_NANOS = 200_000_000L;
    private static final long MAX_QUEUED_BYTES = 8L * 1024 * 1024;

    private final ResponseTally tally = new ResponseTally();
    private InFlightWindow window;
    /** Every command response received across all connections, for the seed barrier. */
    private final AtomicLong commandResponses = new AtomicLong();
    // Answers to scheduled commands only (correlation ids "s<seq>"), so setup and warm-up replies arriving late
    // cannot make the in-flight window under-count what is still queued.
    private final AtomicLong scheduleAnswers = new AtomicLong();

    private Connection[] connections;

    BidiLoadDriver connect(String uri) {
        return connect(uri, 1);
    }

    BidiLoadDriver connect(String uri, int clientCount) {
        var count = Math.max(1, clientCount);
        connections = new Connection[count];
        for (int i = 0; i < count; i++) {
            connections[i] = new Connection(uri, i, tally, commandResponses, scheduleAnswers);
        }
        return this;
    }

    /**
     * Round-trip a create/delete on the first connection until the backend answers, so the timed capture starts
     * against a ready gateway. Mirrors the soak harness's connection warm-up.
     */
    void warmUp(long timeoutSeconds) {
        connections[0].warmUp(timeoutSeconds);
    }

    /**
     * Create {@code cacheCount} caches once and, when {@code subscribe} is set, open a whole-cache patch
     * subscription on each cache from every connection, so each write fans out to all connections. Command-only
     * presets leave {@code subscribe} off so the capture holds the command path alone.
     */
    /**
     * Create {@code cacheCount} caches (counter caches, under the same ids, when {@code counters} is set) and, when
     * {@code fanout} is given, open its subscriptions on every connection.
     */
    void setupCaches(int cacheCount, FanoutSpec fanout, boolean counters) {
        var creator = connections[0];
        for (int i = 0; i < cacheCount; i++) {
            creator.command(counters ? WsOp.CREATE_COUNTER_CACHE : WsOp.CREATE_CACHE, "create-" + i, cacheId(i),
                    null, null, 0L);
        }
        if (fanout == null) {
            return;
        }
        var cacheIds = new ArrayList<String>();
        for (int i = 0; i < cacheCount; i++) {
            cacheIds.add(cacheId(i));
        }
        var groups = fanout.groups(cacheIds);
        for (var connection : connections) {
            for (int g = 0; g < groups.size(); g++) {
                connection.subscribeFanout("sub-" + connection.index + "-" + g, groups.get(g), fanout.modeName());
            }
        }
        log.info("Opened {} {} {} subscriptions on each of {} connections", groups.size(), fanout.selector(),
                fanout.modeName(), connections.length);
    }

    /**
     * Drive single-key writes across the caches for {@code seconds} at {@code ratePerSecond} (<= 0 means
     * unbounded), cycling keys within {@code keySpace} and sending {@code valueSizeBytes}-sized values, so the
     * gateway continuously streams updates and regenerates near-cache patches. Writes are round-robined across the
     * connections so {@code ratePerSecond} is the aggregate target. A steady, paced rate keeps the gateway off its
     * saturation point so the profile reflects real work, not websocket backpressure. Returns the number of writes
     * issued.
     */
    long drive(long seconds, int cacheCount, int keySpace, int valueSizeBytes, int ratePerSecond) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        var updatesAtStart = new long[connections.length];
        for (int i = 0; i < connections.length; i++) {
            updatesAtStart[i] = connections[i].streamUpdates.get();
        }
        long next = start;
        long writes = 0;
        while (System.nanoTime() < deadline) {
            var connection = connections[(int) (writes % connections.length)];
            var cacheId = cacheId((int) (writes % cacheCount));
            var key = "k" + (writes % keySpace);
            // A changing value each write so every overwrite is a real merge-patch (a constant value would be a
            // no-op patch and stream nothing after the first baseline), keeping the near-cache patch path hot.
            connection.command(WsOp.ADD_CACHE_ENTRY, "w" + writes, cacheId, key, value(valueSizeBytes, writes), 0L);
            writes++;
            for (var c : connections) {
                if (c.failed) {
                    throw new IllegalStateException("Load driver socket " + c.index + " failed during drive");
                }
            }
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
        long totalUpdates = 0;
        for (int i = 0; i < connections.length; i++) {
            totalUpdates += connections[i].streamUpdates.get() - updatesAtStart[i];
        }
        log.info("Drove {} writes in {}s ({}/s target) across {} connections; {} stream updates observed",
                writes, seconds, ratePerSecond, connections.length, totalUpdates);
        return writes;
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
     * the connections, recording every command response's status into {@link #tally()}. Returns the number of
     * commands issued.
     */
    long driveSchedule(long seconds, ProfileScenario scenario) {
        var schedule = new KeyOpSchedule(scenario);
        // One window for the driver's lifetime (seed, warm-up and capture alike), so its outstanding count stays
        // exact across calls and a drain really leaves nothing queued.
        if (window == null) {
            window = new InFlightWindow(scenario.workload() + " schedule", scheduleAnswers::get);
        }
        java.util.function.LongConsumer issue = seq -> {
            if (schedule.op(seq).expectsAnswer()) {
                window.acquire();
            }
            var connection = connections[schedule.connectionIndex(seq, connections.length)];
            var cacheId = cacheId(schedule.cacheIndex(seq));
            var key = schedule.key(seq);
            var op = schedule.op(seq);
            var corr = "s" + seq;
            switch (op) {
                case GET -> connection.command(WsOp.GET_CACHE_ENTRY, corr, cacheId, key, null, 0L);
                case ADD, ADD_HELD, ADD_EXPIRING -> connection.command(WsOp.ADD_CACHE_ENTRY, corr, cacheId, key,
                        KeyOpSchedule.value(scenario.valueSizeBytes(), seq), schedule.ttlMillis(op));
                case PATCH -> connection.command(WsOp.PATCH_CACHE_ENTRY, corr, cacheId, key,
                        KeyOpSchedule.patch(seq), 0L);
                case REMOVE -> connection.command(WsOp.REMOVE_CACHE_ENTRY, corr, cacheId, key, null, 0L);
                case CANCEL_REMOVAL -> connection.command(WsOp.CANCEL_CACHE_ITEM_REMOVAL, corr, cacheId, key, null, 0L);
                case COUNTER_ADD, COUNTER_ADD_HELD, COUNTER_ADD_EXPIRING -> connection.command(WsOp.ADD_COUNTER_ENTRY,
                        corr, cacheId, key, null, schedule.ttlMillis(op), KeyOpSchedule.counterValue(seq));
                case COUNTER_GET -> connection.command(WsOp.GET_COUNTER_ENTRY, corr, cacheId, key, null, 0L);
                case COUNTER_CANCEL_REMOVAL -> connection.command(WsOp.CANCEL_COUNTER_ITEM_REMOVAL, corr, cacheId, key,
                        null, 0L);
                case INCREMENT -> connection.command(WsOp.INCREMENT_COUNTER_ENTRY, corr, cacheId, key, null, 0L,
                        KeyOpSchedule.COUNTER_DELTA);
                case DECREMENT -> connection.command(WsOp.DECREMENT_COUNTER_ENTRY, corr, cacheId, key, null, 0L,
                        KeyOpSchedule.COUNTER_DELTA);
                case COUNTER_SET -> connection.command(WsOp.SET_COUNTER_ENTRY, corr, cacheId, key, null, 0L,
                        KeyOpSchedule.counterValue(seq));
                case COUNTER_REMOVE -> connection.command(WsOp.REMOVE_COUNTER_ENTRY, corr, cacheId, key, null, 0L);
                case GET_ALL -> connection.command(WsOp.GET_CACHE_ENTRIES, corr, cacheId, null, null, 0L);
                case COUNTER_GET_ALL -> connection.command(WsOp.GET_COUNTER_ENTRIES, corr, cacheId, null, null, 0L);
                case GET_HASH -> connection.command(WsOp.GET_CACHE_HASH, corr, cacheId, null, null, 0L);
                case COUNTER_GET_HASH -> connection.command(WsOp.GET_COUNTER_HASH, corr, cacheId, null, null, 0L);
                case STATS, LIST_CACHES -> connection.command(WsOp.GET_CACHE_STATS, corr, null, null, null, 0L);
                case COUNTER_STATS, LIST_COUNTER_CACHES -> connection.command(WsOp.GET_COUNTER_STATS, corr, null, null,
                        null, 0L);
                case TIMERS -> connection.command(WsOp.GET_TIMERS, corr, null, null, null, 0L);
                case BULK -> connection.bulk(corr, schedule.bulkSteps(seq), scenario.valueSizeBytes());
                case SUBSCRIBE -> connection.subscribe(corr, cacheId, false);
                case SUBSCRIBE_SNAPSHOT -> connection.subscribe(corr, cacheId, true);
                case UNSUBSCRIBE -> connection.unsubscribe(corr, cacheId);
                case CREATE_CACHE -> connection.command(WsOp.CREATE_CACHE, corr, cacheId, null, null, 0L);
                case CLEAR_CACHE -> connection.command(WsOp.CLEAR_CACHE, corr, cacheId, null, null, 0L);
                case DELETE_CACHE -> connection.command(WsOp.DELETE_CACHE, corr, cacheId, null, null, 0L);
            }
            for (var c : connections) {
                if (c.failed) {
                    throw new IllegalStateException("Load driver socket " + c.index + " failed during drive");
                }
            }
        };
        // A seed (e.g. COUNTER_POINT's counter creates) is issued in full before anything else, so no get or
        // increment can reach a counter that does not exist yet, however short the first window is.
        if (scheduleSeq < schedule.seedOps()) {
            var seedTarget = commandResponses.get() + (schedule.seedOps() - scheduleSeq);
            PacedLoop.runRange(scheduleSeq, schedule.seedOps(), scenario.seedRatePerSecond(), issue);
            SeedBarrier.await(commandResponses::get, seedTarget, SeedBarrier.timeoutSeconds(schedule.seedOps(), scenario.seedRatePerSecond()),
                    scenario.workload() + " seed");
            log.info("Seeded {} {} operations before driving", schedule.seedOps() - scheduleSeq, scenario.workload());
            scheduleSeq = schedule.seedOps();
        }
        var seqBase = scheduleSeq;
        var issued = PacedLoop.run(seconds, scenario.ratePerSecond(), n -> issue.accept(seqBase + n));
        scheduleSeq += issued;
        window.logThrottling();
        log.info("Issued {} {} commands in {}s ({}/s target) across {} connections", issued, scenario.workload(),
                seconds, scenario.ratePerSecond(), connections.length);
        return issued;
    }

    /** Command-response statuses recorded while {@link ResponseTally#start() started}. */
    ResponseTally tally() {
        return tally;
    }

    /**
     * Fail if any connection received no stream updates at all while writes were being driven. A silent
     * connection means it never actually subscribed (or its socket dropped), which would otherwise pass as a
     * deceptively cheap profile. Mirrors the one-directional streaming harness's fan-out health check.
     */
    void assertFanOutHealthy(long totalWrites) {
        if (totalWrites <= 0) {
            return;
        }
        long silent = 0;
        for (var connection : connections) {
            if (connection.streamUpdates.get() == 0) {
                silent++;
            }
        }
        long finalSilent = silent;
        assertEquals(0, silent,
                () -> finalSilent + " of " + connections.length + " bidi connections received no stream updates "
                        + "while their caches were driven - the fan-out did not reach every subscribed client. "
                        + "Check the subscriptions and websocket backpressure");
    }

    private static String value(int valueSizeBytes, long sequence) {
        if (valueSizeBytes <= 0) {
            return "{\"v\":" + sequence + "}";
        }
        return "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + sequence + "}";
    }

    private static String cacheId(int i) {
        return "profcache-" + i;
    }

    @Override
    public void close() {
        if (connections != null) {
            for (var connection : connections) {
                if (connection != null) {
                    connection.close();
                }
            }
        }
    }

    /** One independent bidi websocket connection: its own socket, client and stream-update tally. */
    private static final class Connection {

        private final int index;
        // Only populated while capturing is on (warm-up), so nothing accumulates during the steady load.
        private final Map<String, String> commandResponses = new ConcurrentHashMap<>();
        private final Map<String, String> bulkFailures = new ConcurrentHashMap<>();
        private final AtomicLong streamUpdates = new AtomicLong();
        private final ResponseTally tally;
        private final AtomicLong responsesSeen;
        private final AtomicLong scheduleAnswers;
        private volatile boolean capturing;
        private volatile boolean failed;

        private final CompletableFuture<Void> connected = new CompletableFuture<>();
        private final OkHttpClient client;
        private final WebSocket webSocket;

        private Connection(String uri, int index, ResponseTally tally, AtomicLong responsesSeen, AtomicLong scheduleAnswers) {
            this.index = index;
            this.tally = tally;
            this.responsesSeen = responsesSeen;
            this.scheduleAnswers = scheduleAnswers;
            this.client = new OkHttpClient.Builder()
                    .pingInterval(30, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .build();
            this.webSocket = client.newWebSocket(new Request.Builder().url(uri).build(), new WebSocketListener() {
                @Override
                public void onOpen(WebSocket ws, Response response) {
                    connected.complete(null);
                }

                @Override
                public void onMessage(WebSocket ws, String text) {
                    dispatch(text);
                }

                @Override
                public void onFailure(WebSocket ws, Throwable t, Response response) {
                    failed = true;
                    if (!connected.isDone()) {
                        connected.completeExceptionally(t);
                    }
                    log.warn("Load driver socket {} failure", index, t);
                }
            });
            try {
                connected.get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("Could not connect bidi load driver connection " + index
                        + " to " + uri, e);
            }
        }

        private void warmUp(long timeoutSeconds) {
            capturing = true;
            var warmupCache = "__bidi_profile_warmup__";
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (System.nanoTime() < deadline) {
                var corr = "warmup-" + System.nanoTime();
                command(WsOp.CREATE_CACHE, corr, warmupCache, null, null, 0L);
                var status = awaitResponse(corr, 2);
                if ("SUCCESS".equals(status) || "CACHE_EXISTS".equals(status)) {
                    command(WsOp.DELETE_CACHE, "warmup-del-" + System.nanoTime(), warmupCache, null, null, 0L);
                    capturing = false;
                    commandResponses.clear();
                    log.info("Bidi gateway ready after warm-up");
                    return;
                }
                LockSupport.parkNanos(IDLE_PARK_NANOS);
            }
            capturing = false;
            throw new IllegalStateException("Bidi gateway not ready within " + timeoutSeconds + "s");
        }

        private void command(WsOp op, String correlationId, String cacheId, String key, String value, long ttl) {
            command(op, correlationId, cacheId, key, value, ttl, 0L);
        }

        private void command(WsOp op, String correlationId, String cacheId, String key, String value, long ttl,
                             long counterValue) {
            var frame = MAPPER.createObjectNode();
            frame.put("type", BidiClientMessage.COMMAND);
            frame.put("op", op.name());
            frame.put("correlationId", correlationId);
            if (cacheId != null) {
                frame.put("cacheId", cacheId);
            }
            if (key != null) {
                frame.put("key", key);
            }
            if (value != null) {
                frame.put("value", value);
            }
            frame.put("ttl", ttl);
            frame.put("counterValue", counterValue);
            send(frame.toString());
        }

        private void send(String frame) {
            // Seeding runs far faster than steady load and send() silently drops frames once OkHttp's 16 MiB
            // outbound queue is full, so hold back while the queue is deep.
            while (webSocket.queueSize() > MAX_QUEUED_BYTES && !failed) {
                LockSupport.parkNanos(100_000);
            }
            webSocket.send(frame);
        }

        private void bulk(String correlationId, List<KeyOpSchedule.BulkStep> steps, int valueSizeBytes) {
            var frame = MAPPER.createObjectNode();
            frame.put("type", BidiClientMessage.BULK);
            frame.put("correlationId", correlationId);
            var operations = frame.putArray("operations");
            for (var step : steps) {
                var operation = operations.addObject();
                operation.put("operationType", switch (step.op()) {
                    case ADD -> "ADD_ITEM";
                    case GET -> "GET_ITEM";
                    case INCREMENT -> "INCREMENT_COUNTER";
                    case COUNTER_GET -> "GET_COUNTER";
                    default -> throw new IllegalStateException("No bulk mapping for " + step.op());
                });
                operation.put("requestId", correlationId + "-" + operations.size());
                operation.put("cacheId", cacheId(step.cacheIndex()));
                operation.put("key", step.key());
                if (step.op() == KeyOpSchedule.Op.ADD) {
                    operation.put("value", KeyOpSchedule.value(valueSizeBytes, step.seq()));
                }
                if (step.op() == KeyOpSchedule.Op.INCREMENT) {
                    operation.put("counterValue", KeyOpSchedule.COUNTER_DELTA);
                }
            }
            send(frame.toString());
        }

        private void subscribe(String correlationId, String cacheId, boolean sendSnapshot) {
            var frame = MAPPER.createObjectNode();
            frame.put("type", BidiClientMessage.SUBSCRIBE);
            frame.put("correlationId", correlationId);
            frame.put("counters", false);
            frame.put("sendSnapshot", sendSnapshot);
            var selector = frame.putArray("caches").addObject();
            selector.put("cacheId", cacheId);
            selector.put("mode", "FULL");
            send(frame.toString());
        }

        private void unsubscribe(String correlationId, String cacheId) {
            var frame = MAPPER.createObjectNode();
            frame.put("type", BidiClientMessage.UNSUBSCRIBE);
            frame.put("correlationId", correlationId);
            frame.put("counters", false);
            frame.put("cacheId", cacheId);
            send(frame.toString());
        }

        private void subscribeFanout(String correlationId, FanoutSpec.Group group, String mode) {
            var frame = MAPPER.createObjectNode();
            frame.put("type", BidiClientMessage.SUBSCRIBE);
            frame.put("correlationId", correlationId);
            frame.put("counters", false);
            frame.put("sendSnapshot", false);
            ArrayNode caches = frame.putArray("caches");
            for (int i = 0; i < group.cacheIds().size(); i++) {
                ObjectNode selector = caches.addObject();
                selector.put("cacheId", group.cacheIds().get(i));
                if (group.keys() != null) {
                    selector.put("key", group.keys().get(i));
                }
                selector.put("mode", mode);
            }
            webSocket.send(frame.toString());
        }

        private String awaitResponse(String correlationId, long withinSeconds) {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(withinSeconds);
            while (System.nanoTime() < deadline) {
                var status = commandResponses.remove(correlationId);
                if (status != null) {
                    return status;
                }
                LockSupport.parkNanos(10_000_000L);
            }
            return null;
        }

        private void dispatch(String text) {
            final JsonNode node;
            try {
                node = MAPPER.readTree(text);
            } catch (Exception e) {
                return;
            }
            switch (node.path("type").asText("")) {
                case BidiServerMessage.STREAM_UPDATE -> streamUpdates.incrementAndGet();
                case BidiServerMessage.COMMAND_RESPONSE -> {
                    answered(node);
                    tally.record(node.path("status").asText("UNKNOWN"));
                    if (capturing) {
                        var corr = node.path("correlationId").asText(null);
                        if (corr != null) {
                            commandResponses.put(corr, node.path("status").asText("UNKNOWN"));
                        }
                    }
                }
                case BidiServerMessage.ENTRIES, BidiServerMessage.STATS, BidiServerMessage.TIMERS -> {
                    // Batched reads answer once per request on the final batch.
                    if (node.path("endOfBatch").asBoolean(false)) {
                        answered(node);
                        tally.record(node.path("status").asText("UNKNOWN"));
                    }
                }
                case BidiServerMessage.ERROR -> {
                    answered(node);
                    tally.record("ERROR");
                }
                case BidiServerMessage.BULK_RESPONSE -> {
                    // A bulk request answers in one or more batches; it succeeds only if every operation did.
                    var corr = node.path("correlationId").asText("");
                    for (var operation : node.path("operationResponses")) {
                        var status = operation.path("status").asText("UNKNOWN");
                        if (!"SUCCESS".equals(status)) {
                            bulkFailures.putIfAbsent(corr, status);
                        }
                    }
                    if (node.path("endOfBatch").asBoolean(false)) {
                        answered(node);
                        var failure = bulkFailures.remove(corr);
                        tally.record(failure == null ? "SUCCESS" : failure);
                    }
                }
                case BidiServerMessage.SUBSCRIBED -> {
                    // The ack carries no status: a failed subscribe answers with an error frame instead.
                    answered(node);
                    tally.record("SUCCESS");
                }
                case BidiServerMessage.HASH -> {
                    answered(node);
                    tally.record(node.path("status").asText("UNKNOWN"));
                }
                default -> {
                    // subscribe acks, errors etc. are not needed by the load driver.
                }
            }
        }

        private void answered(JsonNode node) {
            responsesSeen.incrementAndGet();
            var corr = node.path("correlationId").asText("");
            if (corr.length() > 1 && corr.charAt(0) == 's' && Character.isDigit(corr.charAt(1))) {
                scheduleAnswers.incrementAndGet();
            }
        }

        private void close() {
            if (webSocket != null) {
                webSocket.close(1000, "profiling complete");
            }
            if (client != null) {
                client.dispatcher().executorService().shutdown();
                client.connectionPool().evictAll();
            }
        }
    }
}
