package com.bhf.aeroncache.profiling.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Drives async-profiler's {@code asprof} binary against the gateway child's pid: one capture recording CPU and
 * allocation events together into a single JFR (only JFR output can carry multiple events). When no asprof
 * binary is configured ({@code -Pprofile.asprof} unset) every call is a no-op, so the orchestrator still runs
 * the workload unprofiled - handy for a local smoke test without the native profiler.
 */
public final class AsyncProfilerControl {

    private static final Logger log = LogManager.getLogger(AsyncProfilerControl.class);

    private final String asprof;
    private final String allocInterval;

    /**
     * @param asprof        path to the {@code asprof} binary, or {@code null}/blank to disable profiling.
     * @param allocInterval allocation sampling interval, e.g. {@code 512k}.
     */
    public AsyncProfilerControl(String asprof, String allocInterval) {
        this.asprof = asprof;
        this.allocInterval = allocInterval;
    }

    public boolean enabled() {
        return asprof != null && !asprof.isBlank();
    }

    /** Start a combined cpu+alloc capture on {@code pid}, written to {@code jfr} when stopped. */
    public void start(long pid, Path jfr) throws Exception {
        if (!enabled()) {
            log.warn("async-profiler disabled (no -Pprofile.asprof); running workload without profiling");
            return;
        }
        if (jfr.getParent() != null) {
            Files.createDirectories(jfr.getParent());
        }
        run(List.of(asprof, "start", "-e", "cpu", "--alloc", allocInterval,
                "-f", jfr.toString(), Long.toString(pid)));
        log.info("async-profiler started on pid {} -> {}", pid, jfr);
    }

    /** Stop the capture on {@code pid}, flushing the JFR configured at {@link #start}. */
    public void stop(long pid) throws Exception {
        if (!enabled()) {
            return;
        }
        run(List.of(asprof, "stop", Long.toString(pid)));
        log.info("async-profiler stopped on pid {}", pid);
    }

    private void run(List<String> command) throws Exception {
        var process = new ProcessBuilder(command).inheritIO().start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("asprof timed out: " + command);
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("asprof failed (exit " + process.exitValue() + "): " + command);
        }
    }
}
