package com.bhf.aeroncache.profiling.streamingws;

import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import java.util.concurrent.atomic.AtomicLong;

/**
 * One streaming-WebSocket subscription: the subscription is encoded in the connect URL, and every text frame
 * the gateway streams is counted. Runs in the (unprofiled) orchestrator.
 */
final class WsStreamSubscriber implements StreamSubscriber {

    private final AtomicLong updates = new AtomicLong();
    private final WebSocket webSocket;

    WsStreamSubscriber(OkHttpClient client, String url) {
        this.webSocket = client.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override
            public void onMessage(WebSocket ws, String text) {
                updates.incrementAndGet();
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                // Non-fatal for a profiling run; the aggregate update count still reflects what streamed.
            }
        });
    }

    @Override
    public long updateCount() {
        return updates.get();
    }

    @Override
    public void close() {
        webSocket.close(1000, "profiling complete");
    }
}
