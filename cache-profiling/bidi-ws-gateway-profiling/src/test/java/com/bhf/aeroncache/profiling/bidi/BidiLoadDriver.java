package com.bhf.aeroncache.profiling.bidi;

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

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * A lean, profiling-tuned bidi websocket load driver: it stands up a set of caches with patch subscriptions
 * and then drives a steady stream of single-key writes so the gateway continuously encodes commands, streams
 * updates and regenerates near-cache patches. Unlike the soak client it keeps no expectation model and does
 * not verify correctness - it only generates representative load. It runs entirely in the (unprofiled)
 * orchestrator, so its own cost never enters the gateway's profile.
 */
final class BidiLoadDriver implements AutoCloseable {

    private static final Logger log = LogManager.getLogger(BidiLoadDriver.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long IDLE_PARK_NANOS = 200_000_000L;

    // Only populated while capturing is on (warm-up), so nothing accumulates during the steady load.
    private final Map<String, String> commandResponses = new ConcurrentHashMap<>();
    private final AtomicLong streamUpdates = new AtomicLong();
    private volatile boolean capturing;
    private volatile boolean failed;

    private final CompletableFuture<Void> connected = new CompletableFuture<>();
    private OkHttpClient client;
    private WebSocket webSocket;

    BidiLoadDriver connect(String uri) {
        client = new OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        webSocket = client.newWebSocket(new Request.Builder().url(uri).build(), new WebSocketListener() {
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
                log.warn("Load driver socket failure", t);
            }
        });
        try {
            connected.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Could not connect bidi load driver to " + uri, e);
        }
        return this;
    }

    /**
     * Round-trip a create/delete until the backend answers, so the timed capture starts against a ready
     * gateway. Mirrors the soak harness's connection warm-up.
     */
    void warmUp(long timeoutSeconds) {
        capturing = true;
        var warmupCache = "__bidi_profile_warmup__";
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            var corr = "warmup-" + System.nanoTime();
            command(WsOp.CREATE_CACHE, corr, warmupCache, null, null);
            var status = awaitResponse(corr, 2);
            if ("SUCCESS".equals(status) || "CACHE_EXISTS".equals(status)) {
                command(WsOp.DELETE_CACHE, "warmup-del-" + System.nanoTime(), warmupCache, null, null);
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

    /** Create {@code cacheCount} caches and open a whole-cache patch subscription on each. */
    void setupCaches(int cacheCount) {
        for (int i = 0; i < cacheCount; i++) {
            var cacheId = cacheId(i);
            command(WsOp.CREATE_CACHE, "create-" + i, cacheId, null, null);
            subscribePatch("sub-" + i, cacheId);
        }
    }

    /**
     * Drive single-key writes across the caches for {@code seconds} at {@code ratePerSecond} (<= 0 means
     * unbounded), cycling keys within {@code keySpace} and sending {@code valueSizeBytes}-sized values, so the
     * gateway continuously streams updates and regenerates near-cache patches. A steady, paced rate keeps the
     * gateway off its saturation point so the profile reflects real work, not websocket backpressure. Returns
     * the number of writes issued.
     */
    long drive(long seconds, int cacheCount, int keySpace, int valueSizeBytes, int ratePerSecond) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        var updatesAtStart = streamUpdates.get();
        long next = start;
        long writes = 0;
        while (System.nanoTime() < deadline) {
            var cacheId = cacheId((int) (writes % cacheCount));
            var key = "k" + (writes % keySpace);
            // A changing value each write so every overwrite is a real merge-patch (a constant value would be a
            // no-op patch and stream nothing after the first baseline), keeping the near-cache patch path hot.
            command(WsOp.ADD_CACHE_ENTRY, "w" + writes, cacheId, key, value(valueSizeBytes, writes));
            writes++;
            if (failed) {
                throw new IllegalStateException("Load driver socket failed during drive");
            }
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
        log.info("Drove {} writes in {}s ({}/s target); {} stream updates observed",
                writes, seconds, ratePerSecond, streamUpdates.get() - updatesAtStart);
        return writes;
    }

    private void command(WsOp op, String correlationId, String cacheId, String key, String value) {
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
        frame.put("ttl", 0L);
        frame.put("counterValue", 0L);
        webSocket.send(frame.toString());
    }

    private void subscribePatch(String correlationId, String cacheId) {
        var frame = MAPPER.createObjectNode();
        frame.put("type", BidiClientMessage.SUBSCRIBE);
        frame.put("correlationId", correlationId);
        frame.put("counters", false);
        frame.put("sendSnapshot", false);
        ArrayNode caches = frame.putArray("caches");
        ObjectNode selector = caches.addObject();
        selector.put("cacheId", cacheId);
        selector.put("mode", "PATCH");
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
                if (capturing) {
                    var corr = node.path("correlationId").asText(null);
                    if (corr != null) {
                        commandResponses.put(corr, node.path("status").asText("UNKNOWN"));
                    }
                }
            }
            default -> {
                // subscribe acks, entries, errors etc. are not needed by the load driver.
            }
        }
    }

    private static String cacheId(int i) {
        return "profcache-" + i;
    }

    private static String value(int valueSizeBytes, long sequence) {
        if (valueSizeBytes <= 0) {
            return "{\"v\":" + sequence + "}";
        }
        return "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + sequence + "}";
    }

    @Override
    public void close() {
        if (webSocket != null) {
            webSocket.close(1000, "profiling complete");
        }
        if (client != null) {
            client.dispatcher().executorService().shutdown();
            client.connectionPool().evictAll();
        }
    }
}
