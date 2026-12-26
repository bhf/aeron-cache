package com.bhf.aeroncache.services;

import com.bhf.aeroncache.AeronCache;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.HighResolutionClock;
import org.agrona.concurrent.IdleStrategy;

/**
 * An {@link Agent} abstraction of an AeronCache Client that is run
 * via an {@link org.agrona.concurrent.AgentRunner}.
 */
@Log4j2
@RequiredArgsConstructor
public abstract class AbstractClientAgent implements Agent {

    @Getter
    final AeronCache cluster;
    @Getter
    final InboundCacheRequestSource inboundRequestSource;
    final IdleStrategy idleStrategy;
    final String roleName;
    final boolean keepAliveEnabled;
    final boolean pollEgressEnabled;


    volatile boolean isEnabled = true;

    @Getter
    private final int KEEPALIVE_INTERVAL = 200;

    @Getter
    @Setter
    long lastKeepAlive = 0;

    @Override
    public void onStart() {
        log.info("Starting cache client agent");
        Agent.super.onStart();
    }

    /**
     * The core duty cycle of the Agent. Checks the request queue
     * for requests to be encoded for the cache, handles heartbeats
     * and also polling the egress for messages from the cluster.
     *
     * @return
     * @throws Exception
     */
    @Override
    public int doWork() throws Exception {
        if(isEnabled) {
            return runSingleCycle();
        }

        return 0;
    }

    public int runSingleCycle() {
        if (keepAliveEnabled) {
            handleKeepAlive(cluster);
        }

        int workCount = processInboundMessages(inboundRequestSource);
        if (pollEgressEnabled) {
            workCount+=cluster.pollEgress();
        }
        workCount+=processResponses();

        return workCount;
    }

    public abstract int processInboundMessages(InboundCacheRequestSource inboundRequestSource);

    /**
     * Process any responses from the cluster that are not decoded inline during egress polling. The default
     * is a no-op (variants whose egress listener decodes inline need nothing here); the queued variant uses
     * this to drain and decode the egress response ring buffer on the agent thread.
     */
    protected int processResponses() {
        return 0;
    }

    private void handleKeepAlive(AeronCache cluster) {
        long now = HighResolutionClock.epochMillis();

        if (now > lastKeepAlive + KEEPALIVE_INTERVAL) {
            cluster.sendKeepAlive();
            lastKeepAlive = now;
        }
    }

    @Override
    public void onClose() {
        log.info("Closing agent for {}", roleName);
        Agent.super.onClose();
    }

    @Override
    public String roleName() {
        return roleName;
    }
}
