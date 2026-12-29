package com.bhf.aeroncache.integration.sse;

import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.CacheTestEndpoints;
import com.bhf.aeroncache.integration.config.SSECacheTestEndpoints;
import com.bhf.aeroncache.integration.config.WSCacheTestEndpoints;
import com.bhf.aeroncache.integration.streaming.AbstractSubscriberChurnTests;
import com.bhf.aeroncache.integration.streaming.WSStreamingHelper;
import com.bhf.aeroncache.integration.utils.CacheTestUtils;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = false, useTestContainersEnvironment = true)
class EphemeralSSESubscriberChurnTests extends AbstractSubscriberChurnTests {

    private static final int READ_TIMEOUT_MILLIS = 30_000;

    private final SSECacheTestEndpoints endpoints = new SSECacheTestEndpoints();

    public EphemeralSSESubscriberChurnTests() {
        super(new WSStreamingHelper(new WSCacheTestEndpoints()));
    }

    @Test
    @DisplayName("Should keep an idle stream alive with a comment that clients do not see as an event")
    void shouldSendKeepAliveAsComment(BackendTestResource backend) throws IOException {
        // Arrange
        var cacheId = "EphemeralSSESubscriberChurnTestsKeepAlive";
        CacheTestUtils.createCache(cacheId, backend, new CacheTestEndpoints());
        var connection = open(backend, List.of(cacheId));
        var reader = awaitSubscribed(connection);

        // Act: read the idle stream up to and including the first keep-alive.
        var lines = new ArrayList<String>();
        do {
            lines.add(reader.readLine());
        } while (lines.getLast() != null && !lines.getLast().contains("keepalive"));
        connection.disconnect();

        // Assert: it is a comment line, and nothing else was sent.
        MatcherAssert.assertThat(lines.getLast(), Matchers.is(":keepalive"));
        lines.removeLast();
        MatcherAssert.assertThat(lines, Matchers.everyItem(Matchers.emptyString()));
    }

    @Override
    protected Runnable connectSubscriber(BackendTestResource backend, List<String> cacheIds) {
        try {
            var connection = open(backend, cacheIds);
            awaitSubscribed(connection);
            return connection::disconnect;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private HttpURLConnection open(BackendTestResource backend, List<String> cacheIds) throws IOException {
        var path = cacheIds.size() == 1 ? endpoints.getStreamingApiPrefix() : endpoints.getStreamingMultiCacheApiPrefix();
        var uri = URI.create(backend.getBaseSSEUri() + ":" + backend.getSsePort() + path + String.join(",", cacheIds));
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setRequestProperty("Accept", "text/event-stream");
        connection.setReadTimeout(READ_TIMEOUT_MILLIS);
        return connection;
    }

    /** Read past the subscription ack: its event line, then its data line. */
    private static BufferedReader awaitSubscribed(HttpURLConnection connection) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(connection.getInputStream()));
        String line;
        do {
            line = reader.readLine();
            if (line == null) {
                throw new IOException("Stream closed before the subscription was confirmed");
            }
        } while (!line.equals("event:" + SubscriptionAck.SUBSCRIBED));
        reader.readLine();
        return reader;
    }

    @Override
    protected String metricsBaseUri(BackendTestResource backend) {
        return backend.getBaseSSEUri();
    }

    @Override
    protected int metricsPort(BackendTestResource backend) {
        return backend.getSsePort();
    }
}
