package com.bhf.aeroncache.integration.chaos;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Reaches an in-cluster service through {@code kubectl proxy}. Unlike a port-forward it is not tied to one
 * pod, so it survives the pod behind the service being replaced; unlike a NodePort it does not need a
 * route to the node, which Docker Desktop does not provide.
 */
public final class ServiceProxy implements AutoCloseable {

    private static final String LISTENING = "Starting to serve on ";

    private final Process process;
    private final String baseUrl;

    public ServiceProxy(String context, String namespace, String service, int port) throws IOException {
        process = new ProcessBuilder("kubectl", "--context", context, "proxy", "--port=0")
                .redirectErrorStream(true)
                .start();
        // Not closed: closing it would close the proxy's stdout while it is still running.
        var output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        var line = output.readLine();
        if (line == null || !line.startsWith(LISTENING)) {
            process.destroy();
            throw new IllegalStateException("kubectl proxy did not start: " + line);
        }
        baseUrl = "http://" + line.substring(LISTENING.length()).trim()
                + "/api/v1/namespaces/" + namespace + "/services/" + service + ":" + port + "/proxy";
    }

    public String baseUrl() {
        return baseUrl;
    }

    @Override
    public void close() {
        process.destroy();
    }
}
