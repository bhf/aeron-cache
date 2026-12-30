package com.bhf.aeroncache.integration.chaos;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Parameters of a chaos run, read from the {@code -Pchaos.*} properties the module build forwards.
 *
 * @param scenario        name of the manifest under {@code k8s/chaos/scenarios}, without its extension.
 * @param kubeContext     kube context to inject into. Deliberately has no default, so a run can never land
 *                        on whichever context happens to be current.
 * @param baseline        how long to drive load before injecting, and again after recovery.
 * @param recoveryTimeout how long to wait for the cluster to recover before reporting that it did not.
 * @param failOnViolation whether a violated check fails the run rather than only being reported.
 */
public record ChaosConfig(
        String scenario,
        String kubeContext,
        String namespace,
        String clusterName,
        int members,
        String httpServiceName,
        int httpServicePort,
        int writers,
        int writesPerSecond,
        Duration requestTimeout,
        Duration baseline,
        Duration recoveryTimeout,
        boolean failOnViolation,
        Path scenarioDir,
        Path reportDir) {

    public static ChaosConfig load() {
        return new ChaosConfig(
                required("chaos.scenario"),
                required("chaos.kubeContext"),
                prop("chaos.namespace", "aeroncache"),
                prop("chaos.clusterName", "aeroncache-cluster"),
                Integer.parseInt(prop("chaos.members", "3")),
                prop("chaos.httpServiceName", "aeroncache-http"),
                Integer.parseInt(prop("chaos.httpServicePort", "7070")),
                Integer.parseInt(prop("chaos.writers", "4")),
                Integer.parseInt(prop("chaos.writesPerSecond", "50")),
                Duration.ofMillis(Long.parseLong(prop("chaos.requestTimeoutMillis", "2000"))),
                Duration.ofSeconds(Long.parseLong(prop("chaos.baselineSeconds", "20"))),
                Duration.ofSeconds(Long.parseLong(prop("chaos.recoveryTimeoutSeconds", "300"))),
                Boolean.parseBoolean(prop("chaos.failOnViolation", "false")),
                Path.of(required("chaos.scenarioDir")),
                Path.of(required("chaos.reportDir")));
    }

    private static String prop(String name, String dflt) {
        var raw = System.getProperty(name);
        return raw == null || raw.isBlank() ? dflt : raw.trim();
    }

    private static String required(String name) {
        var value = prop(name, null);
        if (value == null) {
            throw new IllegalStateException(name + " must be set");
        }
        return value;
    }
}
