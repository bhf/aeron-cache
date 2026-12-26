package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.AbstractClientAgent;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import io.aeron.cluster.client.AeronCluster;
import org.agrona.concurrent.Agent;
import org.agrona.concurrent.IdleStrategy;

/**
 * An {@link Agent} implementation of an AeronCache Client that is run
 * via an {@link org.agrona.concurrent.AgentRunner}.
 * <p>
 * Accepts messages pre-encoded in a format that the cluster is expecting (typically via a
 * {@link PreEncodedRingBufferInboundCacheRequestSource}) and offers them to an {@link AeronCluster} instance.
 * <p>
 * A good option when you're not too worried about head of line blocking on
 * the publishing side (you take the hit of encoding the payload before it hits the agent thread)
 * and want to minimise the work this agent does e.g. with a lower KEEPALIVE_INTERVAL.
 */
public class ClusterClientAgent extends AbstractClientAgent {

    public ClusterClientAgent(AeronCache cluster, InboundCacheRequestSource inboundRequestSource, IdleStrategy idleStrategy, String roleName, boolean keepAliveEnabled, boolean pollEgressEnabled) {
        super(cluster, inboundRequestSource, idleStrategy, roleName, keepAliveEnabled, pollEgressEnabled);
    }

    @Override
    public int processInboundMessages(InboundCacheRequestSource inboundRequestSource) {
        return inboundRequestSource.poll();
    }

}
