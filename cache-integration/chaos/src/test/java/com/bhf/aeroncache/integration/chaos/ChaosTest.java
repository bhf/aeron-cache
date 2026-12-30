package com.bhf.aeroncache.integration.chaos;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs one Litmus scenario against a deployed cluster under write load and reports what clients saw.
 *
 * <p>A run that could not test anything (unhealthy before the fault, or no fault injected) always fails.
 * Violations found after a genuine fault are reported, and fail the run only with
 * {@code chaos.failOnViolation}.
 */
class ChaosTest {

    private static final Logger log = LogManager.getLogger(ChaosTest.class);
    private static final String NOT_VERIFIED = "The run ended before acknowledged writes were read back";
    private static final Duration HEALTHY_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration LITMUS_TIMEOUT = Duration.ofMinutes(10);

    @Test
    void survivesScenario() throws Exception {
        var config = ChaosConfig.load();
        try (var http = new ServiceProxy(config.kubeContext(), config.namespace(),
                config.httpServiceName(), config.httpServicePort())) {
            var cacheId = "chaos-" + System.currentTimeMillis();
            runScenario(config, new CacheHttpClient(http.baseUrl(), cacheId, config.requestTimeout()));
        }
    }

    private static void runScenario(ChaosConfig config, CacheHttpClient client) throws Exception {
        // Arrange: a healthy cluster taking writes.
        var kubectl = new Kubectl(config.kubeContext(), config.namespace());
        var scenario = new ChaosScenario(kubectl, config);
        var report = new ChaosReport();
        report.put("scenario", config.scenario());
        log.info("Running {} against {}", config.scenario(), config.kubeContext());

        var probe = new ClusterProbe(kubectl, config.clusterName(), config.members());
        assertTrue(await(HEALTHY_TIMEOUT, () -> probe.snapshot().healthy()), "Cluster was not healthy before the fault");
        client.createCache();

        Map<String, String> acknowledged;
        try (var monitor = new ClusterMonitor(probe);
             var load = new WriteLoad(client, config.writers(), config.writesPerSecond())) {
            Thread.sleep(config.baseline());
            report.put("baselineLongestWriteGapMs", load.takeLongestGap().toMillis());
            assertTrue(!load.acknowledged().isEmpty(), "No write was acknowledged before the fault");
            assertTrue(!monitor.sawDegradation(), "Cluster degraded before the fault: " + monitor.latest());

            // Act: inject the fault, then wait for Litmus to finish and the cluster to recover.
            var target = scenario.resolveTarget(monitor.latest());
            log.info("Injecting {} into {}", config.scenario(), target);
            scenario.inject(target);
            var completed = await(LITMUS_TIMEOUT, scenario::completed);
            var recovered = await(config.recoveryTimeout(), () ->
                    monitor.healthy() && load.sinceLastAck().compareTo(config.requestTimeout()) < 0);
            Thread.sleep(config.baseline());

            var litmus = scenario.result();
            report.put("target", target);
            report.put("litmusVerdict", litmus.verdict());
            report.put("litmusFailure", litmus.failure());
            report.put("leaderAfter", monitor.healthy() ? monitor.latest().leader() : "none");
            report.put("longestWriteGapMs", load.takeLongestGap().toMillis());
            report.put("clusterDegradedMs", monitor.degradedFor() == null ? "n/a" : monitor.degradedFor().toMillis());
            report.check(recovered, "The cluster did not recover: " + monitor.latest());
            report.check("Pass".equals(litmus.verdict()), "Litmus verdict was " + litmus.verdict());

            assertTrue(completed, "Litmus did not finish the experiment");
            assertTrue(litmus.targeted(), "Litmus did not inject the fault: " + litmus);

            load.close();
            acknowledged = load.acknowledged();
            report.put("acknowledgedWrites", acknowledged.size());
            report.put("unacknowledgedWrites", load.unacknowledged());
            report.check(false, NOT_VERIFIED);
        } finally {
            report.writeTo(config.reportDir());
        }

        // Assert: every acknowledged write is still there.
        verify(client, acknowledged, report);
        report.violations().remove(NOT_VERIFIED);
        report.writeTo(config.reportDir());
        log.info("Report written to {}", config.reportDir());
        if (report.violations().isEmpty()) {
            client.deleteCache();
        } else {
            log.warn("Violations: {}", report.violations());
        }
        if (config.failOnViolation()) {
            assertEquals(List.of(), report.violations());
        }
    }

    private static void verify(CacheHttpClient client, Map<String, String> acknowledged, ChaosReport report) {
        var lost = new ConcurrentLinkedQueue<String>();
        var wrong = new ConcurrentLinkedQueue<String>();
        var unanswered = new ConcurrentLinkedQueue<String>();
        acknowledged.entrySet().parallelStream().forEach(write -> {
            var key = write.getKey();
            var read = client.get(key);
            switch (read.status()) {
                case MISSING -> lost.add(key);
                case UNANSWERED -> unanswered.add(key);
                case FOUND -> {
                    if (!write.getValue().equals(read.value())) {
                        wrong.add(key);
                    }
                }
            }
        });
        report.put("lostWrites", lost.size());
        report.put("wrongValues", wrong.size());
        report.put("unverifiedWrites", unanswered.size());
        report.check(lost.isEmpty(), lost.size() + " acknowledged writes lost, e.g. " + sample(lost));
        report.check(wrong.isEmpty(), wrong.size() + " keys hold the wrong value, e.g. " + sample(wrong));
        report.check(unanswered.isEmpty(), unanswered.size() + " writes could not be read back to verify");
    }

    private static List<String> sample(Collection<String> keys) {
        return keys.stream().limit(5).toList();
    }

    private static boolean await(Duration timeout, BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(1000);
        }
        return true;
    }
}
