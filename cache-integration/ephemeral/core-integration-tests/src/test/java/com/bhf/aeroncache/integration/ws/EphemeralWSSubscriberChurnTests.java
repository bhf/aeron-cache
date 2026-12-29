package com.bhf.aeroncache.integration.ws;

import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.bhf.aeroncache.integration.BackendTestResource;
import com.bhf.aeroncache.integration.config.BackendTestConfig;
import com.bhf.aeroncache.integration.config.SSECacheTestEndpoints;
import com.bhf.aeroncache.integration.config.WSCacheTestEndpoints;
import com.bhf.aeroncache.integration.streaming.AbstractSubscriberChurnTests;
import com.bhf.aeroncache.integration.streaming.SSEStreamingHelper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

@BackendTestConfig(httpEnabled = true, wsEnabled = true, sseEnabled = true, useClusteredMode = false, useTestContainersEnvironment = true)
class EphemeralWSSubscriberChurnTests extends AbstractSubscriberChurnTests {

    private final HttpClient client = HttpClient.newHttpClient();
    private final WSCacheTestEndpoints endpoints = new WSCacheTestEndpoints();

    public EphemeralWSSubscriberChurnTests() {
        super(new SSEStreamingHelper(new SSECacheTestEndpoints()));
    }

    @Override
    protected Runnable connectSubscriber(BackendTestResource backend, List<String> cacheIds) {
        var path = cacheIds.size() == 1 ? endpoints.getStreamingApiPrefix() : endpoints.getStreamingMultiCacheApiPrefix();
        var uri = URI.create(backend.getBaseWsUri() + ":" + backend.getWsPort() + path + String.join(",", cacheIds));
        var ready = new CompletableFuture<Void>();
        var webSocket = client.newWebSocketBuilder().buildAsync(uri, new WebSocket.Listener() {
            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                if (data.toString().contains(SubscriptionAck.SUBSCRIBED)) {
                    ready.complete(null);
                }
                ws.request(1);
                return null;
            }
        }).join();
        ready.orTimeout(30, TimeUnit.SECONDS).join();
        return () -> webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "Done").join();
    }

    @Override
    protected String metricsBaseUri(BackendTestResource backend) {
        return backend.getBaseWsUri().replaceFirst("^ws", "http");
    }

    @Override
    protected int metricsPort(BackendTestResource backend) {
        return backend.getWsPort();
    }
}
