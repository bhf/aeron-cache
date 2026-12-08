package com.bhf.aeroncache.profiling;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * A small machine-readable summary written alongside the JFR, so a run's inputs (scenario, backend, durations)
 * and the artifact it produced are captured even when the capture is inspected later or elsewhere.
 */
public record ProfileReport(String gateway, String backend, long warmupSeconds, long durationSeconds,
                            long gatewayPid, String jfrPath) {

    private static final Logger log = LogManager.getLogger(ProfileReport.class);

    public void writeTo(Path path) {
        var json = """
                {
                  "gateway": "%s",
                  "backend": "%s",
                  "warmupSeconds": %d,
                  "durationSeconds": %d,
                  "gatewayPid": %d,
                  "jfr": "%s",
                  "capturedAt": "%s"
                }
                """.formatted(gateway, backend, warmupSeconds, durationSeconds, gatewayPid, jfrPath, Instant.now());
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
}
