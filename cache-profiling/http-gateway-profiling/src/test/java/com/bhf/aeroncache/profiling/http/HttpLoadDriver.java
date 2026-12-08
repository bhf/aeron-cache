package com.bhf.aeroncache.profiling.http;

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
    private static final RequestBody EMPTY_BODY = RequestBody.create(new byte[0], null);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    private OkHttpClient client;
    private String base;

    HttpLoadDriver connect(String baseUrl) {
        var dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(512);
        dispatcher.setMaxRequestsPerHost(512);
        this.client = new OkHttpClient.Builder().dispatcher(dispatcher).build();
        this.base = baseUrl + "/api/v1/cache/";
        return this;
    }

    /** Create a warm-up cache until the gateway answers, so the timed capture starts against a ready backend. */
    void warmUp(long timeoutSeconds) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            try (var response = client.newCall(putCache("__http_profile_warmup__")).execute()) {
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
        for (int i = 0; i < cacheCount; i++) {
            try (var response = client.newCall(putCache(cacheId(i))).execute()) {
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
            if (ThreadLocalRandom.current().nextDouble() < readRatio) {
                enqueue(new Request.Builder().url(base + cacheId + "/" + key).get().build());
            } else {
                enqueue(new Request.Builder().url(base + cacheId).post(itemBody(key, valueSizeBytes, issued)).build());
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
        log.info("Issued {} requests in {}s ({}/s target, readRatio {}); {} completed, {} errors",
                issued, seconds, ratePerSecond, readRatio,
                completed.get() - completedAtStart, errors.get() - errorsAtStart);
        return issued;
    }

    private void enqueue(Request request) {
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onResponse(Call call, Response response) {
                // A near-cache read miss answers 404 (prime-and-return); that is expected gateway work, not an error.
                try (response) {
                    completed.incrementAndGet();
                }
            }

            @Override
            public void onFailure(Call call, IOException e) {
                errors.incrementAndGet();
            }
        });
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
        if (client != null) {
            client.dispatcher().executorService().shutdown();
            client.connectionPool().evictAll();
        }
    }
}
