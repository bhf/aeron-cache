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
    private final String asprofLib;
    private final String allocInterval;

    /**
     * @param asprof        path to the {@code asprof} binary, or {@code null}/blank to disable profiling.
     * @param allocInterval allocation sampling interval, e.g. {@code 512k}.
     */
    public AsyncProfilerControl(String asprof, String allocInterval) {
        this(asprof, null, allocInterval);
    }

    /**
     * @param asprof        path to the {@code asprof} binary, or {@code null}/blank to disable attach profiling.
     * @param asprofLib     path to {@code libasyncProfiler.so}, or {@code null}/blank to disable the startup agent.
     * @param allocInterval allocation sampling interval, e.g. {@code 512k}.
     */
    public AsyncProfilerControl(String asprof, String asprofLib, String allocInterval) {
        this.asprof = asprof;
        this.asprofLib = asprofLib;
        this.allocInterval = allocInterval;
    }

    public boolean enabled() {
        return asprof != null && !asprof.isBlank();
    }

    public boolean agentEnabled() {
        return asprofLib != null && !asprofLib.isBlank();
    }

    /**
     * The {@code -agentpath} JVM argument that starts a combined cpu+alloc capture at JVM init, writing the JFR
     * to {@code jfr}. Used for the snapshot <em>load</em> profile, whose recovery ({@code onStart} -&gt;
     * {@code loadSnapshot}) runs before an attach could catch it, so the profiler must be live from the first
     * instruction. The running session is ended and flushed by {@link #stop} (asprof can stop a session an
     * agent started), so stopping at the readiness barrier excludes any shutdown-time snapshot work.
     */
    public String agentJvmArg(Path jfr) {
        return "-agentpath:" + asprofLib + "=start,event=cpu,alloc=" + allocInterval + ",jfr,file=" + jfr;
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
