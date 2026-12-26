package com.bhf.aeroncache.profiling.http;

import com.bhf.aeroncache.profiling.load.InFlightWindow;
import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.profiling.load.PacedLoop;
import com.bhf.aeroncache.profiling.load.ResponseTally;
import com.bhf.aeroncache.profiling.load.SeedBarrier;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Dispatcher;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * A lean, profiling-tuned HTTP load driver for the cache gateway's {@code /api/v1/cache} routes: it creates
 * caches ({@code PUT}), then drives a steady, rate-paced mix of writes ({@code POST} a changing value) and
 * reads ({@code GET} a key) so the gateway continuously exercises its request path, backend round-trips and
 * near-cache reads. Requests are issued asynchronously so throughput is paced by the target rate, not by
 * round-trip latency. Runs entirely in the (unprofiled) orchestrator.
 */
final class HttpLoadDriver implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(HttpLoadDriver.class);

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_QUEUED_CALLS = 4096;
    private static final RequestBody EMPTY_BODY = RequestBody.create(new byte[0], null);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final ResponseTally tally = new ResponseTally();
    private InFlightWindow window;

    // One independent client per driving connection. Each has its own dispatcher and connection pool, so the
    // gateway sees clientCount distinct client connection sets rather than one. Warm-up and cache creation use
    // client 0; the steady drive round-robins requests across all of them.
    private OkHttpClient[] clients;
    private String base;
    private String countersBase;
    private String apiBase;

    HttpLoadDriver connect(String baseUrl) {
        return connect(baseUrl, 1);
    }

    HttpLoadDriver connect(String baseUrl, int clientCount) {
        var count = Math.max(1, clientCount);
        this.clients = new OkHttpClient[count];
        for (int i = 0; i < count; i++) {
            var dispatcher = new Dispatcher();
            dispatcher.setMaxRequests(512);
            dispatcher.setMaxRequestsPerHost(512);
            // A slow operation queues up to an in-flight window of requests; time it out generously so a deep but
            // bounded backlog reads as slow, not failed.
            this.clients[i] = new OkHttpClient.Builder().dispatcher(dispatcher)
                    .readTimeout(Duration.ofSeconds(120)).build();
        }
        this.base = baseUrl + "/api/v1/cache/";
        this.countersBase = baseUrl + "/api/v1/counters/";
        this.apiBase = baseUrl + "/api/v1/";
        return this;
    }

    /** Create a warm-up cache until the gateway answers, so the timed capture starts against a ready backend. */
    void warmUp(long timeoutSeconds) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            try (var response = clients[0].newCall(putCache("__http_profile_warmup__")).execute()) {
                if (response.isSuccessful() || response.code() == 409) {
                    log.info("HTTP gateway ready after warm-up");
                    return;
                }
            } catch (IOException notReadyYet) {
                // backend still connecting
            }
            LockSupport.parkNanos(200_000_000L);
        }
        throw new IllegalStateException("HTTP gateway not ready within " + timeoutSeconds + "s");
    }

    /** Create {@code cacheCount} caches to drive load against. */
    void setupCaches(int cacheCount) {
        setupCaches(cacheCount, false);
    }

    /** As {@link #setupCaches(int)}, creating counter caches (same ids) when {@code counters} is set. */
    void setupCaches(int cacheCount, boolean counters) {
        for (int i = 0; i < cacheCount; i++) {
            var create = counters
                    ? new Request.Builder().url(countersBase + cacheId(i)).put(EMPTY_BODY).build()
                    : putCache(cacheId(i));
            try (var response = clients[0].newCall(create).execute()) {
                if (!response.isSuccessful() && response.code() != 409) {
                    throw new IllegalStateException("Could not create cache " + cacheId(i) + ": HTTP " + response.code());
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not create cache " + cacheId(i), e);
            }
        }
    }

    /**
     * Drive a rate-paced read/write mix for {@code seconds}. {@code readRatio} is the fraction of requests that
     * are reads ({@code GET}); the rest are writes ({@code POST}) of a changing value so overwrites are real
     * changes. Returns the number of requests issued.
     */
    long drive(long seconds, int cacheCount, int keySpace, int valueSizeBytes, int ratePerSecond, double readRatio) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        var completedAtStart = completed.get();
        var errorsAtStart = errors.get();
        long next = start;
        long issued = 0;
        while (System.nanoTime() < deadline) {
            var cacheId = cacheId((int) (issued % cacheCount));
            var key = "k" + (issued % keySpace);
            // Round-robin each request across the clients so the fixed aggregate rate is split evenly between them.
            var client = clients[(int) (issued % clients.length)];
            if (ThreadLocalRandom.current().nextDouble() < readRatio) {
                enqueue(client, new Request.Builder().url(base + cacheId + "/" + key).get().build());
            } else {
                enqueue(client, new Request.Builder().url(base + cacheId).post(itemBody(key, valueSizeBytes, issued)).build());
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
        log.info("Issued {} requests in {}s ({}/s target, readRatio {}) across {} clients; {} completed, {} errors",
                issued, seconds, ratePerSecond, readRatio, clients.length,
                completed.get() - completedAtStart, errors.get() - errorsAtStart);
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
     * the clients, recording every response's HTTP status code into {@link #tally()}. Timed adds use the
     * {@code /cache/timed/{cacheId}} route; cancels use {@code /cache/{cacheId}/{key}/cancel-removal}. Returns the
     * number of requests issued.
     */
    long driveSchedule(long seconds, ProfileScenario scenario) {
        var schedule = new KeyOpSchedule(scenario);
        var completedAtStart = completed.get();
        var errorsAtStart = errors.get();
        // One window for the driver's lifetime (seed, warm-up and capture alike), so its outstanding count stays
        // exact across calls and a drain really leaves nothing queued.
        if (window == null) {
            window = new InFlightWindow(scenario.workload() + " schedule", () -> completed.get() + errors.get());
        }
        java.util.function.LongConsumer issue = seq -> {
            window.acquire();
            var client = clients[(int) (seq % clients.length)];
            enqueue(client, scheduledRequest(schedule, seq, scenario.valueSizeBytes()),
                    schedule.op(seq) == KeyOpSchedule.Op.BULK);
        };
        // A seed (e.g. COUNTER_POINT's counter creates) is issued in full before anything else, so no get or
        // increment can reach a counter that does not exist yet, however short the first window is.
        if (scheduleSeq < schedule.seedOps()) {
            var seedTarget = completed.get() + errors.get() + (schedule.seedOps() - scheduleSeq);
            PacedLoop.runRange(scheduleSeq, schedule.seedOps(), scenario.seedRatePerSecond(), issue);
            SeedBarrier.await(() -> completed.get() + errors.get(), seedTarget, SeedBarrier.timeoutSeconds(schedule.seedOps(), scenario.seedRatePerSecond()),
                    scenario.workload() + " seed");
            log.info("Seeded {} {} operations before driving", schedule.seedOps() - scheduleSeq, scenario.workload());
            scheduleSeq = schedule.seedOps();
        }
        var seqBase = scheduleSeq;
        var issued = PacedLoop.run(seconds, scenario.ratePerSecond(), n -> issue.accept(seqBase + n));
        scheduleSeq += issued;
        window.logThrottling();
        log.info("Issued {} {} requests in {}s ({}/s target) across {} clients; {} completed, {} errors", issued,
                scenario.workload(), seconds, scenario.ratePerSecond(), clients.length,
                completed.get() - completedAtStart, errors.get() - errorsAtStart);
        return issued;
    }

    /** HTTP status codes recorded while {@link ResponseTally#start() started}. */
    ResponseTally tally() {
        return tally;
    }

    private Request scheduledRequest(KeyOpSchedule schedule, long seq, int valueSizeBytes) {
        var cacheId = cacheId(schedule.cacheIndex(seq));
        var key = schedule.key(seq);
        var op = schedule.op(seq);
        var itemUrl = base + cacheId + "/" + key;
        return switch (op) {
            case GET -> new Request.Builder().url(itemUrl).get().build();
            case ADD -> new Request.Builder().url(base + cacheId).post(itemBody(key, valueSizeBytes, seq)).build();
            case ADD_HELD, ADD_EXPIRING -> new Request.Builder().url(base + "timed/" + cacheId)
                    .post(jsonBody(body -> {
                        body.put("key", key);
                        body.put("value", KeyOpSchedule.value(valueSizeBytes, seq));
                        body.put("ttl", schedule.ttlMillis(op));
                    })).build();
            case PATCH -> new Request.Builder().url(itemUrl)
                    .patch(jsonBody(body -> body.put("value", KeyOpSchedule.patch(seq)))).build();
            case REMOVE -> new Request.Builder().url(itemUrl).delete().build();
            case CANCEL_REMOVAL -> new Request.Builder().url(itemUrl + "/cancel-removal").post(EMPTY_BODY).build();
            case COUNTER_ADD -> new Request.Builder().url(countersBase + cacheId)
                    .post(jsonBody(body -> {
                        body.put("key", key);
                        body.put("value", KeyOpSchedule.counterValue(seq));
                    })).build();
            case COUNTER_ADD_HELD, COUNTER_ADD_EXPIRING -> new Request.Builder().url(countersBase + "timed/" + cacheId)
                    .post(jsonBody(body -> {
                        body.put("key", key);
                        body.put("value", KeyOpSchedule.counterValue(seq));
                        body.put("ttl", schedule.ttlMillis(op));
                    })).build();
            case COUNTER_GET -> new Request.Builder().url(countersBase + cacheId + "/" + key).get().build();
            case COUNTER_CANCEL_REMOVAL -> new Request.Builder().url(countersBase + cacheId + "/" + key + "/cancel-removal")
                    .post(EMPTY_BODY).build();
            case INCREMENT, DECREMENT -> new Request.Builder()
                    .url(countersBase + (op == KeyOpSchedule.Op.INCREMENT ? "increment/" : "decrement/") + cacheId)
                    .post(jsonBody(body -> {
                        body.put("key", key);
                        body.put("amount", KeyOpSchedule.COUNTER_DELTA);
                    })).build();
            case COUNTER_SET -> new Request.Builder().url(countersBase + "set/" + cacheId)
                    .post(jsonBody(body -> {
                        body.put("key", key);
                        body.put("value", KeyOpSchedule.counterValue(seq));
                    })).build();
            case COUNTER_REMOVE -> new Request.Builder().url(countersBase + cacheId + "/" + key).delete().build();
            case GET_ALL -> new Request.Builder().url(base + cacheId).get().build();
            case COUNTER_GET_ALL -> new Request.Builder().url(countersBase + cacheId).get().build();
            case GET_HASH -> new Request.Builder().url(base + "hash/" + cacheId).get().build();
            case COUNTER_GET_HASH -> new Request.Builder().url(countersBase + "hash/" + cacheId).get().build();
            case STATS -> new Request.Builder().url(apiBase + "stats").get().build();
            case COUNTER_STATS -> new Request.Builder().url(apiBase + "counters-stats").get().build();
            case TIMERS -> new Request.Builder().url(apiBase + "timers").get().build();
            case LIST_CACHES -> new Request.Builder().url(apiBase + "caches").get().build();
            case LIST_COUNTER_CACHES -> new Request.Builder().url(apiBase + "counters-caches").get().build();
            case BULK -> new Request.Builder().url(base + "bulkops").post(bulkBody(schedule, seq, valueSizeBytes)).build();
            case CREATE_CACHE -> putCache(cacheId);
            case CLEAR_CACHE -> new Request.Builder().url(base + cacheId).patch(EMPTY_BODY).build();
            case DELETE_CACHE -> new Request.Builder().url(base + cacheId).delete().build();
            case SUBSCRIBE, SUBSCRIBE_SNAPSHOT, UNSUBSCRIBE ->
                    throw new IllegalStateException("The HTTP gateway has no subscriptions (" + op + ")");
        };
    }

    private static RequestBody bulkBody(KeyOpSchedule schedule, long seq, int valueSizeBytes) {
        return jsonBody(body -> {
            var requestId = "b" + seq;
            body.put("requestId", requestId);
            var operations = body.putArray("operations");
            for (var step : schedule.bulkSteps(seq)) {
                var operation = operations.addObject();
                operation.put("operationType", switch (step.op()) {
                    case ADD -> "ADD_ITEM";
                    case GET -> "GET_ITEM";
                    case INCREMENT -> "INCREMENT_COUNTER";
                    case COUNTER_GET -> "GET_COUNTER";
                    default -> throw new IllegalStateException("No bulk mapping for " + step.op());
                });
                operation.put("requestId", requestId + "-" + operations.size());
                operation.put("cacheId", cacheId(step.cacheIndex()));
                operation.put("key", step.key());
                if (step.op() == KeyOpSchedule.Op.ADD) {
                    operation.put("value", KeyOpSchedule.value(valueSizeBytes, step.seq()));
                }
                if (step.op() == KeyOpSchedule.Op.INCREMENT) {
                    operation.put("counterValue", KeyOpSchedule.COUNTER_DELTA);
                }
            }
        });
    }

    private static RequestBody jsonBody(java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> fill) {
        try {
            var body = MAPPER.createObjectNode();
            fill.accept(body);
            return RequestBody.create(MAPPER.writeValueAsString(body), JSON);
        } catch (Exception e) {
            throw new IllegalStateException("Could not build request body", e);
        }
    }

    private void enqueue(OkHttpClient client, Request request) {
        enqueue(client, request, false);
    }

    /**
     * Send {@code request} asynchronously, recording its HTTP status. A bulk request always answers 200 with a
     * status per operation, so for {@code bulk} the first non-SUCCESS operation status is recorded alongside.
     */
    private void enqueue(OkHttpClient client, Request request, boolean bulk) {
        // Seeding runs far faster than steady load; cap the dispatcher's backlog so a large seed cannot queue
        // unbounded calls (and their bodies) in memory ahead of the gateway.
        while (client.dispatcher().queuedCallsCount() > MAX_QUEUED_CALLS) {
            LockSupport.parkNanos(100_000);
        }
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onResponse(Call call, Response response) {
                // A near-cache read miss answers 404 (prime-and-return); that is expected gateway work, not an error.
                try (response) {
                    var code = Integer.toString(response.code());
                    var failure = bulk && response.code() == 200 ? firstBulkFailure(response) : null;
                    completed.incrementAndGet();
                    tally.record(failure == null ? code : code + ":" + failure);
                }
            }

            @Override
            public void onFailure(Call call, IOException e) {
                errors.incrementAndGet();
                tally.record("IO_FAILURE");
            }
        });
    }

    private static String firstBulkFailure(Response response) {
        try {
            for (var operation : MAPPER.readTree(response.body().byteStream()).path("operationResponses")) {
                var status = operation.path("status").asText("UNKNOWN");
                if (!"SUCCESS".equals(status)) {
                    return status;
                }
            }
            return null;
        } catch (IOException e) {
            return "UNREADABLE_BODY";
        }
    }

    private Request putCache(String cacheId) {
        return new Request.Builder().url(base + cacheId).put(EMPTY_BODY).build();
    }

    private static RequestBody itemBody(String key, int valueSizeBytes, long sequence) {
        var value = valueSizeBytes <= 0
                ? "{\"v\":" + sequence + "}"
                : "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + sequence + "}";
        try {
            var body = MAPPER.createObjectNode();
            body.put("key", key);
            body.put("value", value);
            return RequestBody.create(MAPPER.writeValueAsString(body), JSON);
        } catch (Exception e) {
            throw new IllegalStateException("Could not build put-item body", e);
        }
    }

    private static String cacheId(int i) {
        return "profhttp-" + i;
    }

    @Override
    public void close() {
        if (clients != null) {
            for (var client : clients) {
                if (client != null) {
                    client.dispatcher().executorService().shutdown();
                    client.connectionPool().evictAll();
                }
            }
        }
    }
}
