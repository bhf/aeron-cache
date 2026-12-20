package com.bhf.aeroncache.profiling.streamingws;

import com.bhf.aeroncache.profiling.gateway.AbstractStreamingGatewayProfileTest;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import org.junit.jupiter.api.DisplayName;

/**
 * Isolated CPU+allocation profile of the one-directional streaming websocket gateway. The gateway is the
 * {@link com.bhf.aeroncache.ws.application.WebsocketApplication} streaming routes; writes are driven through the
 * orchestrator's SBE mutation gateway and observed over streaming-WS subscriptions. Only the gateway child JVM
 * is profiled.
 */
@DisplayName("Streaming websocket gateway profiling")
class StreamingWsGatewayProfileTest extends AbstractStreamingGatewayProfileTest {

    @Override
    protected String gatewayName() {
        return "streaming-ws";
    }

    @Override
    protected String gatewayMainClass() {
        return "com.bhf.aeroncache.ws.application.WebsocketApplication";
    }

    @Override
    protected int gatewayPort() {
        return 7071;
    }

    @Override
    protected StreamSubscriberFactory newSubscriberFactory(String host, int port) {
        return new WsStreamSubscriberFactory(host, port);
    }
}
