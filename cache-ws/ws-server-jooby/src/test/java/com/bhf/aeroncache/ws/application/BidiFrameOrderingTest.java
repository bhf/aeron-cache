package com.bhf.aeroncache.ws.application;

import com.bhf.aeroncache.ws.bidi.BidiWsRouteHandler;
import io.jooby.ExecutionMode;
import io.jooby.Jooby;
import io.jooby.ServerOptions;
import io.jooby.WebSocketConfigurer;
import io.jooby.netty.NettyServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real bidi route on a real server, with a handler that records the frames it is given. Every other frame is
 * slow to handle, as a large one is to parse, so frames handled in parallel overtake each other.
 */
@DisplayName("Bidi websocket frame ordering")
class BidiFrameOrderingTest {

    private static final int FRAMES = 200;

    private final List<String> received = new CopyOnWriteArrayList<>();
    private final CountDownLatch allReceived = new CountDownLatch(FRAMES);

    private final HttpClient http = HttpClient.newHttpClient();
    private NettyServer server;
    private int port;

    @BeforeEach
    void setUp() throws IOException {
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        WebsocketApplication.bidiHandler = new RecordingHandler();
        server = new NettyServer(new ServerOptions().setPort(port));
        server.start(Jooby.createApp(server, ExecutionMode.DEFAULT, WebsocketApplication::new));
    }

    @AfterEach
    void tearDown() {
        // Not close(), which would wait for the websocket to be closed.
        http.shutdownNow();
        server.stop();
        WebsocketApplication.bidiHandler = null;
    }

    @Test
    @DisplayName("handles a client's frames in the order they were sent, without waiting for replies")
    void handlesPipelinedFramesInOrder() throws Exception {
        // Arrange
        var sent = IntStream.range(0, FRAMES).mapToObj(Integer::toString).toList();
        var client = http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/api/ws/v1/bidi"), new WebSocket.Listener() { })
                .get(10, TimeUnit.SECONDS);

        // Act
        for (var frame : sent) {
            client.sendText(frame, true).get(10, TimeUnit.SECONDS);
        }

        // Assert
        assertTrue(allReceived.await(20, TimeUnit.SECONDS), "every frame should arrive");
        assertEquals(sent, received);
    }

    private final class RecordingHandler extends BidiWsRouteHandler {

        RecordingHandler() {
            super(null, null, null, null, null);
        }

        @Override
        public void handleBidi(WebSocketConfigurer configurer) {
            configurer.onMessage((ws, message) -> {
                var frame = message.value();
                if (Integer.parseInt(frame) % 2 == 0) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                }
                received.add(frame);
                allReceived.countDown();
            });
        }
    }
}
