package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.handlers.ClusterSessionEventHandler;
import io.aeron.cluster.client.EgressListener;
import io.aeron.cluster.codecs.EventCode;
import io.aeron.logbuffer.Header;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.ringbuffer.RingBuffer;

import java.util.Objects;

/**
 * Egress listener which copies raw SBE response messages into a {@link RingBuffer} so they can be
 * decoded on another thread. Messages are written with {@link #MSG_TYPE_ID}; the SBE header
 * (including the template ID) is preserved in the payload.
 */
@Log4j2
@RequiredArgsConstructor
public class RingBufferAeronCacheClusterListener implements EgressListener {

    public static final int MSG_TYPE_ID = 1;
    private final ClusterSessionEventHandler sessionEventHandler;
    private final RingBuffer ringBuffer;
    private final IdleStrategy idleStrategy;

    @Override
    public void onMessage(
            final long clusterSessionId,
            final long timestamp,
            final DirectBuffer buffer,
            final int offset,
            final int length,
            final Header header) {

        if (length > ringBuffer.maxMsgLength()) {
            log.error("Dropping egress message of length {} exceeding ring buffer max message length {}", length, ringBuffer.maxMsgLength());
            return;
        }

        idleStrategy.reset();
        while (!ringBuffer.write(MSG_TYPE_ID, buffer, offset, length)) {
            idleStrategy.idle();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void onSessionEvent(
            final long correlationId,
            final long clusterSessionId,
            final long leadershipTermId,
            final int leaderMemberId,
            final EventCode code,
            final String detail) {
        log.info(
                "Got session event with correlationId " + correlationId + ", cluster session ID " + clusterSessionId +
                        " leader term ID " + leadershipTermId + ", leader member ID " + leaderMemberId + ", event code " + code + ", details " + detail);
        sessionEventHandler.handleSessionEvent(correlationId, clusterSessionId, leadershipTermId, leaderMemberId, code, detail);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void onNewLeader(
            final long clusterSessionId,
            final long leadershipTermId,
            final int leaderMemberId,
            final String ingressEndpoints) {
        log.info("Got new cluster leader, leaderID " + leaderMemberId + ", leader term Id " + leadershipTermId + ", " +
                "cluster session ID " + clusterSessionId + ", ingress endpoints " + ingressEndpoints);
        sessionEventHandler.handleNewLeader(clusterSessionId, leadershipTermId, leaderMemberId, ingressEndpoints);
    }
}
