package com.bhf.aeroncache.profiling;

import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Shared orchestration for profiling a one-directional streaming gateway (streaming WebSocket or SSE). These
 * edges are read-only, so the harness stands up an (unprofiled) {@link MutationGateway} to apply writes and a
 * pool of subscribers to receive the resulting stream, while only the streaming gateway - forked as its own
 * child JVM - is profiled. Everything except the streaming transport is identical between WS and SSE, so
 * subclasses supply just the gateway main/port and a {@link StreamSubscriberFactory}.
 */
public abstract class AbstractStreamingGatewayProfileTest {

    private static final Logger log = LogManager.getLogger(AbstractStreamingGatewayProfileTest.class);

    private static final long GATEWAY_READY_TIMEOUT_MILLIS = 120_000;
    private static final long MUTATION_CONNECT_TIMEOUT_SECONDS = 120;
    private static final long CACHE_CREATE_TIMEOUT_SECONDS = 30;

    /** Short scenario label, e.g. {@code streaming-ws} or {@code sse}. */
    protected abstract String gatewayName();

    /** Fully-qualified main class of the streaming gateway to fork (e.g. the WS or SSE application). */
    protected abstract String gatewayMainClass();

    /** Port the streaming gateway listens on. */
    protected abstract int gatewayPort();

    /** Build the transport-specific subscriber factory bound to the running gateway. */
    protected abstract StreamSubscriberFactory newSubscriberFactory(String host, int port);

    @Test
    void profileStreamingGateway() throws Exception {
        var durationSeconds = ProfileProps.longProp("profile.durationSeconds", 120);
        var warmupSeconds = ProfileProps.longProp("profile.warmupSeconds", 30);
        var backendName = ProfileProps.str("profile.backend", "clustered");
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        var cacheCount = ProfileProps.intProp("profile.cacheCount", 8);
        var keySpace = ProfileProps.intProp("profile.keySpace", 256);
        var valueSizeBytes = ProfileProps.intProp("profile.valueSizeBytes", 0);
        var mutationsPerSecond = ProfileProps.intProp("profile.mutationsPerSecond", 2000);

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so every component shares the external media driver");

        var jfr = Path.of("build", "reports", "profiling", gatewayName() + "-" + backendName + ".jfr").toAbsolutePath();
        var profiler = new AsyncProfilerControl(asprof, allocInterval);

        ExternalMediaDriver mediaDriver = null;
        Backend backend = null;
        MutationGateway mutation = null;
        JavaProcess gateway = null;
        StreamSubscriberFactory subscribers = null;
        var opened = new ArrayList<StreamSubscriber>();
        try {
            mediaDriver = ExternalMediaDriver.launch(aeronDir);
            log.info("Shared external media driver at {}", mediaDriver.aeronDir());

            backend = Backends.create(backendName, "profile_" + gatewayName());
            backend.start();

            mutation = new MutationGateway();
            mutation.start(aeronDir, MUTATION_CONNECT_TIMEOUT_SECONDS);
            for (int i = 0; i < cacheCount; i++) {
                mutation.createCache(cacheId(i), CACHE_CREATE_TIMEOUT_SECONDS);
            }
            mutation.stopCapturing();

            var gatewayEnv = new HashMap<>(backend.gatewayEnv());
            gatewayEnv.put("AERON_DIR", aeronDir);
            gatewayEnv.put("LAUNCH_EMBEDDED", "false");
            gatewayEnv.put("NEAR_CACHE_ENABLED", "true");
            gateway = GatewayLauncher.launch(gatewayMainClass(), gatewayPort(), gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            subscribers = newSubscriberFactory("localhost", gatewayPort());
            for (int i = 0; i < cacheCount; i++) {
                opened.add(subscribers.subscribePatch(cacheId(i)));
            }
            log.info("Opened {} {} subscriptions", opened.size(), gatewayName());

            // Warm the JIT and near cache before the capture window so the profile reflects steady state.
            drive(mutation, warmupSeconds, cacheCount, keySpace, valueSizeBytes, mutationsPerSecond);

            profiler.start(gateway.pid(), jfr);
            drive(mutation, durationSeconds, cacheCount, keySpace, valueSizeBytes, mutationsPerSecond);
            profiler.stop(gateway.pid());

            long updates = opened.stream().mapToLong(StreamSubscriber::updateCount).sum();
            log.info("{} capture complete: {} stream updates received across {} subscriptions",
                    gatewayName(), updates, opened.size());

            new ProfileReport(gatewayName(), backendName, warmupSeconds, durationSeconds, gateway.pid(), jfr.toString())
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            opened.forEach(CloseHelper::quietClose);
            CloseHelper.quietClose(subscribers);
            if (gateway != null) {
                gateway.close();
            }
            CloseHelper.quietClose(mutation);
            CloseHelper.quietClose(backend);
            CloseHelper.quietClose(mediaDriver);
        }
    }

    private static void drive(MutationGateway mutation, long seconds, int cacheCount, int keySpace,
                              int valueSizeBytes, int ratePerSecond) {
        var intervalNanos = ratePerSecond > 0 ? 1_000_000_000L / ratePerSecond : 0L;
        var start = System.nanoTime();
        var deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        long next = start;
        long writes = 0;
        while (System.nanoTime() < deadline) {
            var cacheId = cacheId((int) (writes % cacheCount));
            var key = "k" + (writes % keySpace);
            // A changing value each write so every overwrite is a real merge-patch, keeping the streaming/near-cache path hot.
            mutation.addEntry(cacheId, key, value(valueSizeBytes, writes));
            writes++;
            if (intervalNanos > 0) {
                next += intervalNanos;
                var sleep = next - System.nanoTime();
                if (sleep > 0) {
                    LockSupport.parkNanos(sleep);
                }
            }
        }
        log.info("Drove {} writes in {}s ({}/s target)", writes, seconds, ratePerSecond);
    }

    protected static String cacheId(int i) {
        return "profstream-" + i;
    }

    private static String value(int valueSizeBytes, long sequence) {
        if (valueSizeBytes <= 0) {
            return "{\"v\":" + sequence + "}";
        }
        return "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + sequence + "}";
    }
}
