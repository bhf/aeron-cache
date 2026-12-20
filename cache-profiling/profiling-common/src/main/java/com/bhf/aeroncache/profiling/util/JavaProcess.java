package com.bhf.aeroncache.profiling.util;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Launches a child JVM that reuses this (orchestrator) JVM's java binary and classpath, so a gateway
 * {@code main} on the orchestrator's classpath can run as its own process. Keeping the gateway in a separate
 * process is what lets async-profiler attach to it alone: the orchestrator's backend, media driver and load
 * driver allocations never enter the gateway's profile.
 */
public final class JavaProcess implements AutoCloseable {

    private final Process process;

    private JavaProcess(Process process) {
        this.process = process;
    }

    /**
     * Fork {@code mainClass} as a child JVM. The child inherits this JVM's classpath and the given extra
     * environment; its stdout/stderr are inherited so child logs appear in the orchestrator's output.
     */
    public static JavaProcess launch(String mainClass, List<String> jvmArgs, Map<String, String> env,
                                     List<String> appArgs) throws IOException {
        var javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var command = new ArrayList<String>();
        command.add(javaBin);
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.addAll(jvmArgs);
        command.add(mainClass);
        command.addAll(appArgs);

        var builder = new ProcessBuilder(command).inheritIO();
        builder.environment().putAll(env);
        return new JavaProcess(builder.start());
    }

    public long pid() {
        return process.pid();
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    /** Poll a TCP connect to {@code host:port} until it succeeds or the timeout elapses. */
    public static boolean awaitTcpPort(String host, int port, long timeoutMillis) {
        var deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            try (var socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 500);
                return true;
            } catch (IOException notReadyYet) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    @Override
    public void close() {
        process.destroy();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}
