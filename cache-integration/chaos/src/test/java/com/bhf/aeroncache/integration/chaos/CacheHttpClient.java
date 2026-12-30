package com.bhf.aeroncache.integration.chaos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** The few HTTP interface calls the chaos load needs, keeping "definitely missing" apart from "no answer". */
public final class CacheHttpClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final String cacheUrl;
    private final Duration timeout;

    public CacheHttpClient(String baseUrl, String cacheId, Duration timeout) {
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout).build();
        this.cacheUrl = baseUrl + "/api/v1/cache/" + cacheId;
        this.timeout = timeout;
    }

    /** The outcome of a read. {@code UNANSWERED} says nothing about whether the key exists. */
    public enum ReadStatus { FOUND, MISSING, UNANSWERED }

    public record ReadResult(ReadStatus status, String value) {
    }

    public void createCache() {
        if (!succeeded(send(request("").PUT(HttpRequest.BodyPublishers.noBody())))) {
            throw new IllegalStateException("Could not create " + cacheUrl);
        }
    }

    public void deleteCache() {
        send(request("").DELETE());
    }

    /** Whether the write was acknowledged. False means the outcome is unknown, not that it was not applied. */
    public boolean put(String key, String value) {
        try {
            var body = JSON.writeValueAsString(Map.of("key", key, "value", value));
            return succeeded(send(request("")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public ReadResult get(String key) {
        var response = send(request("/" + key).GET());
        if (succeeded(response)) {
            return new ReadResult(ReadStatus.FOUND, response.body().path("value").asText());
        }
        var missing = response != null && "UNKNOWN_KEY".equals(status(response));
        return new ReadResult(missing ? ReadStatus.MISSING : ReadStatus.UNANSWERED, null);
    }

    private record Response(int code, JsonNode body) {
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(cacheUrl + path)).timeout(timeout);
    }

    private Response send(HttpRequest.Builder request) {
        try {
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), JSON.readTree(response.body()));
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static boolean succeeded(Response response) {
        return response != null && response.code() / 100 == 2 && "SUCCESS".equals(status(response));
    }

    private static String status(Response response) {
        return response.body().path("operationStatus").asText();
    }
}
