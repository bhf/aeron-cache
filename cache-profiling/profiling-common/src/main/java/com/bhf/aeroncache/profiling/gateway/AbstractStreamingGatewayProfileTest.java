package com.bhf.aeroncache.profiling.gateway;

import com.bhf.aeroncache.profiling.*;
import com.bhf.aeroncache.profiling.backend.Backend;
import com.bhf.aeroncache.profiling.load.KeyOpSchedule;
import com.bhf.aeroncache.profiling.load.PacedLoop;
import com.bhf.aeroncache.profiling.backend.Backends;
import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import com.bhf.aeroncache.profiling.util.AsyncProfilerControl;
import com.bhf.aeroncache.profiling.util.ExternalMediaDriver;
import com.bhf.aeroncache.profiling.util.JavaProcess;
import org.agrona.CloseHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        var scenario = ProfileScenario.read(gatewayName());
        var backendName = scenario.backend();
        var asprof = ProfileProps.str("profile.asprof", null);
        var allocInterval = ProfileProps.str("profile.allocInterval", "512k");
        var gatewayHeap = ProfileProps.str("profile.gatewayMaxHeap", "1g");
        var cacheCount = scenario.cacheCount();
        // COUNTERS on a subscribe-only gateway profiles counter fan-out: readers subscribe to counter caches while
        // the mutation gateway drives the counter lifecycle.
        var counters = scenario.workload() == Workload.COUNTERS;
        var fanout = scenario.workload() == Workload.STREAM_FANOUT ? FanoutSpec.read(scenario) : null;
        // STREAM_FANOUT with profile.fanoutEntity=COUNTERS fans counter increments out through the fan-out shapes.
        var counterCaches = counters || (fanout != null && fanout.counters());
        // How many independent reading clients subscribe to each cache. Raising this fans a single mutation out
        // to N connections on the gateway's (single-writer) egress path without changing the write load, which is
        // the knob for profiling read fan-out. Default 1 keeps the historical one-subscriber-per-cache behaviour.
        var subscribersPerCache = ProfileProps.intProp("profile.subscribersPerCache", 1);
        // Mirror the gateway's runtime default (dsl-json); pass -Pprofile.streamJsonImpl=jackson to profile the
        // original streaming-Jackson path for the A/B comparison. Covers both the streaming-WS and SSE gateways.
        var streamJsonImpl = ProfileProps.str("profile.streamJsonImpl", "dsljson");

        var aeronDir = System.getenv("AERON_DIR");
        assertNotNull(aeronDir, "AERON_DIR must be set (test.env) so every component shares the external media driver");

        var jfr = Path.of("build", "reports", "profiling",
                gatewayName() + "-" + backendName + "-" + streamJsonImpl + ".jfr").toAbsolutePath();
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
                if (counterCaches) {
                    mutation.createCounterCache(cacheId(i), CACHE_CREATE_TIMEOUT_SECONDS);
                } else {
                    mutation.createCache(cacheId(i), CACHE_CREATE_TIMEOUT_SECONDS);
                }
            }
            mutation.stopCapturing();

            var gatewayEnv = new HashMap<>(backend.gatewayEnv());
            gatewayEnv.put("AERON_DIR", aeronDir);
            gatewayEnv.put("LAUNCH_EMBEDDED", "false");
            gatewayEnv.put("NEAR_CACHE_ENABLED", scenario.nearCacheEnv());
            // Select the gateway's streaming JSON codec (jackson | dsljson) for the allocation A/B.
            gatewayEnv.put("STREAM_JSON_IMPL", streamJsonImpl);
            log.info("Profiling {} gateway ({}) with STREAM_JSON_IMPL={}, near cache {}", gatewayName(),
                    scenario.workload(), streamJsonImpl, scenario.nearCache());
            gateway = GatewayLauncher.launch(gatewayMainClass(), gatewayPort(), gatewayEnv, gatewayHeap,
                    GATEWAY_READY_TIMEOUT_MILLIS);

            subscribers = newSubscriberFactory("localhost", gatewayPort());
            if (scenario.workload().churnsSubscriptions()) {
                // The subscriptions are the workload: they are opened and closed by the churn, not held open.
                churn = new SubscriptionChurn(subscribers, mutation, scenario, AbstractStreamingGatewayProfileTest::cacheId);
            } else if (counters) {
                for (int i = 0; i < cacheCount; i++) {
                    for (int s = 0; s < subscribersPerCache; s++) {
                        opened.add(subscribers.subscribeCounters(cacheId(i)));
                    }
                }
                log.info("Opened {} {} counter subscriptions ({} caches x {} subscribers/cache)",
                        opened.size(), gatewayName(), cacheCount, subscribersPerCache);
            } else {
                var cacheIds = new ArrayList<String>();
                for (int i = 0; i < cacheCount; i++) {
                    cacheIds.add(cacheId(i));
                }
                var groups = fanout.groups(cacheIds);
                for (var group : groups) {
                    for (int s = 0; s < subscribersPerCache; s++) {
                        opened.add(subscribers.subscribe(group, fanout));
                    }
                }
                log.info("Opened {} {} {} {} {} subscriptions ({} subscriptions x {} subscribers each)", opened.size(),
                        gatewayName(), fanout.counters() ? "counter" : "cache", fanout.selector(), fanout.modeName(),
                        groups.size(), subscribersPerCache);
            }

            // Warm the JIT and near cache before the capture window so the profile reflects steady state.
            long warmupWrites = drive(mutation, scenario, scenario.warmupSeconds());

            if (churn != null) {
                churn.tally().start();
            }
            profiler.start(gateway.pid(), jfr);
            long captureWrites = drive(mutation, scenario, scenario.durationSeconds());
            profiler.stop(gateway.pid());
            if (churn != null) {
                churn.tally().stop();
                churn.drain();
                if (scenario.expectsAllSuccess()) {
                    churn.tally().assertHealthy(gatewayName() + " " + scenario.workload(), "SUCCESS");
                }
            }

            long updates = opened.stream().mapToLong(StreamSubscriber::updateCount).sum();
            log.info("{} capture complete: {} stream updates received across {} subscriptions",
                    gatewayName(), updates, opened.size());

            // Fan-out health is judged per subscriber, not on an aggregate ratio: merge-patch coalescing legitimately
            // collapses many same-key writes into one delivered patch, so even a single healthy subscriber can receive
            // far fewer updates than were written and an absolute ratio would be noise. The failure this guards against
            // is a reader that silently never connected (the classic cause being OkHttp's maxRequestsPerHost capping
            // long-lived streams, which would otherwise pass as a deceptively cheap profile) - and that shows up
            // unambiguously as a subscription stuck on zero while its cache was being driven throughout.
            long totalWrites = warmupWrites + captureWrites;
            if (totalWrites > 0 && !opened.isEmpty()) {
                long silent = opened.stream().filter(s -> s.updateCount() == 0).count();
                log.info("{} fan-out: {} total updates across {} subscriptions, {} silent; mean {}/subscription",
                        gatewayName(), updates, opened.size(), silent, updates / opened.size());
                assertEquals(0, silent,
                        () -> silent + " of " + opened.size() + " subscriptions received no updates while their caches "
                                + "were driven - the stream fan-out did not reach every reader. Check reader connection "
                                + "limits (e.g. OkHttp maxRequestsPerHost) and orchestrator backpressure");
            }

            new ProfileReport(gatewayName(), backendName, scenario.warmupSeconds(), scenario.durationSeconds(),
                    gateway.pid(), jfr.toString(),
                    scenario.params(Map.of("subscribersPerCache", subscribersPerCache, "streamJsonImpl", streamJsonImpl)))
                    .writeTo(Path.of("build", "reports", "profiling", "summary.json"));
        } finally {
            opened.forEach(CloseHelper::quietClose);
            CloseHelper.quietClose(subscribers);
            if (gateway != null) {
                gateway.close();
            }
            CloseHelper.quietClose(mutation);
            CloseHelper.quietClose(backend);
        }
    }

    /** Counter-lifecycle position, carried across warm-up and capture so the lifecycle never restarts mid-wave. */
    private long counterSeq;

    /** Drives the subscription presets; {@code null} for the others. */
    private SubscriptionChurn churn;

    /** Drive one window of the scenario's workload through the mutation gateway; returns the writes issued. */
    private long drive(MutationGateway mutation, ProfileScenario scenario, long seconds) {
        return switch (scenario.workload()) {
            case COUNTERS -> driveCounters(mutation, scenario, seconds);
            case SUB_SNAPSHOT, SUB_CHURN -> churn.drive(seconds, scenario);
            // Counter fan-out drives the counter fan-out schedule (seed adds, then increments).
            case STREAM_FANOUT -> FanoutSpec.read(scenario).counters()
                    ? driveCounters(mutation, scenario, seconds)
                    : driveWrites(mutation, seconds, scenario.cacheCount(), scenario.keySpace(),
                    scenario.valueSizeBytes(), scenario.ratePerSecond());
            default -> throw new IllegalStateException("No streaming driver for workload " + scenario.workload());
        };
    }

    /** Drive the scenario's counter schedule through the mutation gateway; returns the operations issued. */
    private long driveCounters(MutationGateway mutation, ProfileScenario scenario, long seconds) {
        var schedule = new KeyOpSchedule(scenario);
        var seqBase = counterSeq;
        var issued = PacedLoop.run(seconds, scenario.ratePerSecond(), n -> {
            var seq = seqBase + n;
            mutation.issue(schedule, seq, cacheId(schedule.cacheIndex(seq)), scenario.valueSizeBytes());
        });
        counterSeq += issued;
        log.info("Drove {} counter operations in {}s ({}/s target)", issued, seconds, scenario.ratePerSecond());
        return issued;
    }

    private static long driveWrites(MutationGateway mutation, long seconds, int cacheCount, int keySpace,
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
        return writes;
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
