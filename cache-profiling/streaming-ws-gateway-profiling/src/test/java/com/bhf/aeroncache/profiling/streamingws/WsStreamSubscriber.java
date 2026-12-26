package com.bhf.aeroncache.profiling.streamingws;

import com.bhf.aeroncache.profiling.stream.StreamSubscriber;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One streaming-WebSocket subscription: the subscription is encoded in the connect URL, and every text frame
 * the gateway streams is counted. Runs in the (unprofiled) orchestrator.
 */
final class WsStreamSubscriber implements StreamSubscriber {

    private static final String SUBSCRIBED_ACK = "\"type\":\"subscribed\"";

    private final AtomicLong updates = new AtomicLong();
    private final CountDownLatch answered = new CountDownLatch(1);
    private final Consumer<String> onAnswer;
    private final WebSocket webSocket;

    WsStreamSubscriber(OkHttpClient client, String url) {
        this(client, url, null);
    }

    /** As {@link #WsStreamSubscriber(OkHttpClient, String)}, reporting the subscription's ack or failure once. */
    WsStreamSubscriber(OkHttpClient client, String url, Consumer<String> onAnswer) {
        this.onAnswer = onAnswer;
        this.webSocket = client.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override
            public void onMessage(WebSocket ws, String text) {
                if (answered.getCount() > 0 && text.contains(SUBSCRIBED_ACK)) {
                    answer("SUCCESS");
                }
                updates.incrementAndGet();
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                // Non-fatal for a profiling run; the aggregate update count still reflects what streamed.
                answer("FAILURE");
            }
        });
    }

    private synchronized void answer(String status) {
        if (answered.getCount() > 0) {
            answered.countDown();
            if (onAnswer != null) {
                onAnswer.accept(status);
            }
        }
    }

    @Override
    public boolean awaitAnswer(long timeoutMillis) {
        try {
            return answered.await(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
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
