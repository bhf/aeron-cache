package com.bhf.aeroncache.profiling.backend;

import com.bhf.aeroncache.application.ephemeral.EphemeralCacheApplication;
import org.agrona.CloseHelper;
import org.agrona.concurrent.AgentRunner;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;

/**
 * An ephemeral (unclustered) cache backend, started in-process via {@link EphemeralCacheApplication#start}. It
 * reads {@code LAUNCH_EMBEDDED}/{@code AERON_DIR} from the orchestrator environment, so it attaches to the
 * shared external media driver rather than launching its own. The gateway reaches it over the response-channel
 * protocol on the shared endpoints (defaults {@code localhost:8075} / {@code localhost:8076}, streams 200/201).
 */
public final class EphemeralBackend implements Backend {

    private static final Logger log = LogManager.getLogger(EphemeralBackend.class);

    private static final String REQUEST_ENDPOINT = "localhost:8075";
    private static final String RESPONSE_CONTROL_ENDPOINT = "localhost:8076";
    private static final int REQUEST_STREAM_ID = 200;
    private static final int RESPONSE_STREAM_ID = 201;

    private AgentRunner agentRunner;

    @Override
    public void start() {
        log.info("Launching ephemeral cache on {} (response control {})", REQUEST_ENDPOINT, RESPONSE_CONTROL_ENDPOINT);
        agentRunner = EphemeralCacheApplication.start(REQUEST_ENDPOINT, RESPONSE_CONTROL_ENDPOINT,
                REQUEST_STREAM_ID, RESPONSE_STREAM_ID, true);
    }

    @Override
    public Map<String, String> gatewayEnv() {
        return Map.of(
                "CACHE_MODE", "EPHEMERAL",
                "EPHEMERAL_REQUEST_ENDPOINT", REQUEST_ENDPOINT,
                "EPHEMERAL_RESPONSE_CONTROL_ENDPOINT", RESPONSE_CONTROL_ENDPOINT);
    }

    @Override
    public String name() {
        return "ephemeral";
    }

    @Override
    public void close() {
        CloseHelper.quietClose(agentRunner);
    }
}
