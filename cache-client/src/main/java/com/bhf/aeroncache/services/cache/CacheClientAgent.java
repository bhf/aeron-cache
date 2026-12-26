package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.AbstractClientAgent;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;

/**
 * An {@link Agent} implementation of an AeronCache Client that is run
 * via an {@link org.agrona.concurrent.AgentRunner}.
 * <p>
 * Processes cache requests encoded in an internal format, typically supplied by a
 * {@link RingBufferInboundCacheRequestSource}.
 * <p>
 * A good option when you're worried about head of line blocking on
 * the client publishing side (you do any SBE encoding and logic on this Agent thread).
 * <p>
 * Allows for having multiple client side publishing threads publishing to a
 * {@link ManyToOneRingBuffer} instance.
 */
public class CacheClientAgent extends AbstractClientAgent {


    public CacheClientAgent(AeronCache cluster, InboundCacheRequestSource inboundRequestSource, IdleStrategy idleStrategy,
                            String roleName, boolean keepAliveEnabled, boolean pollEgressEnabled) {
        super(cluster, inboundRequestSource, idleStrategy, roleName, keepAliveEnabled, pollEgressEnabled);
    }

    @Override
    public int processInboundMessages(InboundCacheRequestSource inboundRequestSource) {
        return inboundRequestSource.poll();
    }
}
