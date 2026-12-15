package com.bhf.aeroncache.profiling;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A small machine-readable summary written alongside the JFR, so a run's inputs (scenario, backend, durations)
 * and the artifact it produced are captured even when the capture is inspected later or elsewhere. {@code params}
 * carries any scenario-specific knobs that only apply to some transports (e.g. {@code subscribersPerCache} for the
 * streaming gateways), so the common fields stay uniform across every gateway's report.
 */
public record ProfileReport(String gateway, String backend, long warmupSeconds, long durationSeconds,
                            long gatewayPid, String jfrPath, Map<String, Object> params) {

    private static final Logger log = LogManager.getLogger(ProfileReport.class);

    /** For gateways with no scenario-specific knobs to record: an empty {@code params} object. */
    public ProfileReport(String gateway, String backend, long warmupSeconds, long durationSeconds,
                         long gatewayPid, String jfrPath) {
        this(gateway, backend, warmupSeconds, durationSeconds, gatewayPid, jfrPath, Map.of());
    }

    public ProfileReport {
        params = params == null ? Map.of() : new LinkedHashMap<>(params);
    }

    public void writeTo(Path path) {
        var json = """
                {
                  "gateway": "%s",
                  "backend": "%s",
                  "warmupSeconds": %d,
                  "durationSeconds": %d,
                  "gatewayPid": %d,
                  "jfr": "%s",
                  "params": %s,
                  "capturedAt": "%s"
                }
                """.formatted(gateway, backend, warmupSeconds, durationSeconds, gatewayPid, jfrPath,
                paramsJson(), Instant.now());
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, json);
            log.info("Wrote profile summary to {}", path.toAbsolutePath());
        } catch (IOException e) {
            log.warn("Could not write profile summary to {}", path, e);
        }
    }

    private String paramsJson() {
        if (params.isEmpty()) {
            return "{}";
        }
        var sb = new StringBuilder("{");
        var first = true;
        for (var entry : params.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append('"').append(entry.getKey()).append("\": ").append(renderValue(entry.getValue()));
        }
        return sb.append('}').toString();
    }

    private static String renderValue(Object value) {
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        return '"' + String.valueOf(value) + '"';
    }
}
