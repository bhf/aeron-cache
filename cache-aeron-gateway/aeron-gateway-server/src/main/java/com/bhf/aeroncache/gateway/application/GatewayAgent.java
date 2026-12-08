package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.cache.CacheClientExecutor;
import com.bhf.aeroncache.services.cache.ResponseRingBufferSource;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.HighResolutionClock;

/**
 * The single gateway agent. One thread owns the whole gateway pipeline, so the near cache, the request/response
 * observers and the subscription fan-out map are all single-writer and need no concurrency control.
 * <p>
 * Each duty cycle, in order:
 * <ol>
 *     <li>drain the control queue - HTTP near-cache management and reconnect work, marshalled onto this thread;</li>
 *     <li>poll the client-facing Aeron request subscription and decode requests ({@link GatewayIngressAgent}),
 *     which registers response observers, serves near-cache reads, and offers writes to the backend;</li>
 *     <li>poll backend egress, which copies raw response frames into the response ring buffer (clustered: on this
 *     thread; ephemeral: already done on the connector's own thread, so this is a no-op);</li>
 *     <li>drain and decode the response ring buffer, which resolves observers, writes the near cache and
 *     dispatches streaming updates;</li>
 *     <li>send a backend keep-alive when due.</li>
 * </ol>
 * Ordering matters: egress is polled (3) before the response buffer is drained (4) so a response can be handled
 * the same cycle it arrives. The idle strategy is applied by the owning {@link org.agrona.concurrent.AgentRunner}.
 */
@Log4j2
public class GatewayAgent implements Agent {

    private static final int KEEPALIVE_INTERVAL_MILLIS = 200;
    private static final int MAX_CONTROL_TASKS_PER_CYCLE = 256;

    private final GatewayIngressAgent ingress;
    private final AeronCache cluster;
    private final ResponseRingBufferSource responseSource;
    private final CacheClientExecutor controlQueue;
    private final boolean pollEgressEnabled;
    private final boolean keepAliveEnabled;

    private long lastKeepAlive;

    /**
     * @param ingress           the client-facing Aeron endpoint (request subscription poll, decode, near reads,
     *                          session teardown).
     * @param cluster           the backend cache connection (clustered or ephemeral).
     * @param responseSource    drains and decodes raw egress frames from the response ring buffer.
     * @param controlQueue      control-plane tasks (HTTP near-cache management, reconnect) marshalled to this thread.
     * @param pollEgressEnabled whether to poll backend egress here (true for clustered; harmless for ephemeral,
     *                          whose {@code pollEgress} is a no-op since its connector thread fills the buffer).
     * @param keepAliveEnabled  whether to send backend keep-alives (true for clustered; a no-op for ephemeral).
     */
    public GatewayAgent(GatewayIngressAgent ingress, AeronCache cluster, ResponseRingBufferSource responseSource,
                        CacheClientExecutor controlQueue, boolean pollEgressEnabled, boolean keepAliveEnabled) {
        this.ingress = ingress;
        this.cluster = cluster;
        this.responseSource = responseSource;
        this.controlQueue = controlQueue;
        this.pollEgressEnabled = pollEgressEnabled;
        this.keepAliveEnabled = keepAliveEnabled;
    }

    @Override
    public void onStart() {
        log.info("Starting gateway agent");
        Agent.super.onStart();
    }

    @Override
    public int doWork() {
        int work = 0;
        work += controlQueue.drain(MAX_CONTROL_TASKS_PER_CYCLE);
        work += ingress.doWork();
        if (pollEgressEnabled) {
            work += cluster.pollEgress();
        }
        work += responseSource.poll();
        if (keepAliveEnabled) {
            handleKeepAlive();
        }
        return work;
    }

    private void handleKeepAlive() {
        long now = HighResolutionClock.epochMillis();
        if (now > lastKeepAlive + KEEPALIVE_INTERVAL_MILLIS) {
            cluster.sendKeepAlive();
            lastKeepAlive = now;
        }
    }

    @Override
    public void onClose() {
        ingress.onClose();
        Agent.super.onClose();
    }

    @Override
    public String roleName() {
        return "AeronCache-Gateway";
    }
}
