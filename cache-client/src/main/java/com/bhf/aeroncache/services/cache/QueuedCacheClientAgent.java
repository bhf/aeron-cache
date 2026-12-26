package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.AbstractClientAgent;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.IdleStrategy;

/**
 * An {@link Agent} implementation of an AeronCache client that processes a queue of inbound request commands
 * ({@link CacheClientExecutor}, drained via a {@link QueueInboundCacheRequestSource}) and a ring buffer of raw
 * egress responses (filled by a {@link RingBufferAeronCacheClusterListener}, drained via a
 * {@link ResponseRingBufferSource}).
 * <p>
 * Because both inbound request handling (observer registration + publishing) and response decoding (observer
 * resolution + near cache updates) run on this single agent thread, the request/response observers and the
 * near cache layer need no concurrency control. Egress polling is done here too, so the raw-copy egress
 * listener fills the response ring buffer that this agent then decodes.
 */
public class QueuedCacheClientAgent extends AbstractClientAgent {

    private final ResponseRingBufferSource responseSource;

    public QueuedCacheClientAgent(AeronCache cluster, InboundCacheRequestSource inboundRequestSource,
                                  ResponseRingBufferSource responseSource, IdleStrategy idleStrategy,
                                  String roleName, boolean keepAliveEnabled, boolean pollEgressEnabled) {
        super(cluster, inboundRequestSource, idleStrategy, roleName, keepAliveEnabled, pollEgressEnabled);
        this.responseSource = responseSource;
    }

    @Override
    public int processInboundMessages(InboundCacheRequestSource inboundRequestSource) {
        return inboundRequestSource.poll();
    }

    @Override
    protected int processResponses() {
        return responseSource.poll();
    }
}
