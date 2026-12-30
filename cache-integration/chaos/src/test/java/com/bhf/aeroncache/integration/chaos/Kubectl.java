package com.bhf.aeroncache.integration.chaos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Runs {@code kubectl} pinned to one context and namespace. */
public final class Kubectl {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String context;
    private final String namespace;

    public Kubectl(String context, String namespace) {
        this.context = context;
        this.namespace = namespace;
    }

    public String namespace() {
        return namespace;
    }

    /** Runs the command, failing on a non-zero exit. */
    public String run(String... args) {
        return exec(null, args);
    }

    /** Runs the command and parses its output as JSON. */
    public JsonNode json(String... args) {
        try {
            return JSON.readTree(run(args));
        } catch (IOException e) {
            throw new UncheckedIOException("kubectl did not return JSON", e);
        }
    }

    public void apply(String manifest) {
        exec(manifest, "apply", "-f", "-");
    }

    private String exec(String stdin, String... args) {
        var command = new ArrayList<>(List.of("kubectl", "--context", context, "-n", namespace));
        command.addAll(List.of(args));
        try {
            var process = new ProcessBuilder(command).redirectErrorStream(true).start();
            try (var out = process.getOutputStream()) {
                if (stdin != null) {
                    out.write(stdin.getBytes(StandardCharsets.UTF_8));
                }
            }
            var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            var exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException(String.join(" ", command) + " exited " + exit + ": " + output.trim());
            }
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not run kubectl", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running kubectl", e);
        }
    }
}
