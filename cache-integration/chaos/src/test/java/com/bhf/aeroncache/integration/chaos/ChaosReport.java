package com.bhf.aeroncache.integration.chaos;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Collects what a run measured and writes it as JSON and as a Markdown job summary. */
public final class ChaosReport {

    private final Map<String, Object> measurements = new LinkedHashMap<>();
    private final List<String> violations = new ArrayList<>();

    public void put(String name, Object value) {
        measurements.put(name, value);
    }

    /** Records a violation if the check did not hold. */
    public void check(boolean held, String violation) {
        if (!held) {
            violations.add(violation);
        }
    }

    public List<String> violations() {
        return violations;
    }

    public void writeTo(Path dir) throws IOException {
        Files.createDirectories(dir);

        var json = new LinkedHashMap<>(measurements);
        json.put("violations", violations);
        Files.writeString(dir.resolve("summary.json"),
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(json));

        var markdown = new StringBuilder("## Chaos: ").append(measurements.get("scenario")).append("\n\n");
        markdown.append(violations.isEmpty() ? "No violations.\n" : "**Violations:**\n\n");
        violations.forEach(v -> markdown.append("- ").append(v).append('\n'));
        markdown.append("\n| Measurement | Value |\n|---|---|\n");
        measurements.forEach((k, v) -> markdown.append("| ").append(k).append(" | ").append(v).append(" |\n"));
        Files.writeString(dir.resolve("summary.md"), markdown);
    }
}
