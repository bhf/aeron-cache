package com.bhf.aeroncache.profiling.sse;

import com.bhf.aeroncache.profiling.gateway.AbstractStreamingGatewayProfileTest;
import com.bhf.aeroncache.profiling.stream.StreamSubscriberFactory;
import org.junit.jupiter.api.DisplayName;

/**
 * Isolated CPU+allocation profile of the SSE streaming gateway. The gateway is the
 * {@link com.bhf.aeroncache.sse.application.SSEApplication}; writes are driven through the orchestrator's SBE
 * mutation gateway and observed over SSE subscriptions. Only the gateway child JVM is profiled.
 */
@DisplayName("SSE gateway profiling")
class SseGatewayProfileTest extends AbstractStreamingGatewayProfileTest {

    @Override
    protected String gatewayName() {
        return "sse";
    }

    @Override
    protected String gatewayMainClass() {
        return "com.bhf.aeroncache.sse.application.SSEApplication";
    }

    @Override
    protected int gatewayPort() {
        return 7072;
    }

    @Override
    protected StreamSubscriberFactory newSubscriberFactory(String host, int port) {
        return new SseStreamSubscriberFactory(host, port);
    }
}
