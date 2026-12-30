package com.bhf.aeroncache.integration.chaos;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.util.regex.Pattern;

/**
 * A {@code ChaosEngine} manifest from {@code k8s/chaos/scenarios}. The manifest names the kind of pod it is
 * aimed at in its {@value #TARGET_ANNOTATION} annotation; the matching pod is looked up just before the
 * fault is injected, because leadership moves, and replaces {@code ${TARGET_PODS}}.
 */
public final class ChaosScenario {

    private static final String TARGET_ANNOTATION = "aeroncache.io/chaos-target";
    private static final Pattern TARGET = Pattern.compile(Pattern.quote(TARGET_ANNOTATION) + ":\\s*(\\S+)");

    private final Kubectl kubectl;
    private final String name;
    private final String manifest;

    public ChaosScenario(Kubectl kubectl, ChaosConfig config) throws IOException {
        this.kubectl = kubectl;
        this.name = config.scenario();
        this.manifest = Files.readString(config.scenarioDir().resolve(name + ".yaml"));
    }

    /** What Litmus concluded. {@code targeted} is whether it reports having hit the pod at all. */
    public record Result(String verdict, boolean targeted, String failure) {
    }

    /** Resolves the pod this scenario is aimed at. New kinds of target are added here. */
    public String resolveTarget(ClusterProbe.Snapshot cluster) {
        var matcher = TARGET.matcher(manifest);
        var target = matcher.find() ? matcher.group(1) : null;
        return switch (target) {
            case "leader" -> cluster.leader();
            case null, default -> throw new IllegalStateException(
                    name + " has an unsupported " + TARGET_ANNOTATION + ": " + target);
        };
    }

    /** Applies the engine, first clearing any earlier run so its verdict cannot be mistaken for this one. */
    public void inject(String targetPod) {
        kubectl.run("delete", "chaosengine", name, "--ignore-not-found", "--wait=true");
        kubectl.run("delete", "chaosresult", "-l", "chaosUID", "--ignore-not-found", "--wait=true");
        kubectl.apply(manifest
                .replace("${NAMESPACE}", kubectl.namespace())
                .replace("${TARGET_PODS}", targetPod));
    }

    public boolean completed() {
        return "completed".equals(kubectl.json("get", "chaosengine", name, "-o", "json")
                .path("status").path("engineStatus").asText());
    }

    public Result result() {
        for (JsonNode result : kubectl.json("get", "chaosresult", "-o", "json").path("items")) {
            if (name.equals(result.path("spec").path("engine").asText())) {
                var status = result.path("status");
                var experiment = status.path("experimentStatus");
                return new Result(
                        experiment.path("verdict").asText("none"),
                        !status.path("history").path("targets").isEmpty(),
                        experiment.path("errorOutput").path("reason").asText(""));
            }
        }
        return new Result("none", false, "Litmus produced no ChaosResult");
    }
}
