package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.services.InboundCacheRequestSource;

/**
 * An {@link InboundCacheRequestSource} that drains {@link CacheClientCommand}s from a {@link CacheClientExecutor}
 * and executes them on the cache client agent thread.
 * <p>
 * Unlike {@link RingBufferInboundCacheRequestSource}, which carries pre-normalised requests through a byte ring
 * buffer, this source carries whole command objects (capturing their result consumers), so observer registration
 * happens on the agent thread - keeping the observers and near cache single threaded.
 */
public class QueueInboundCacheRequestSource implements InboundCacheRequestSource {

    private final CacheClientExecutor executor;
    private final int maxCommandsPerPoll;

    /**
     * @param executor           the command hand-off drained on each poll.
     * @param maxCommandsPerPoll the most commands to execute per poll, bounding per-cycle work so a burst of
     *                           inbound requests cannot starve response processing on the agent thread.
     */
    public QueueInboundCacheRequestSource(CacheClientExecutor executor, int maxCommandsPerPoll) {
        this.executor = executor;
        this.maxCommandsPerPoll = maxCommandsPerPoll;
    }

    @Override
    public int poll() {
        return executor.drain(maxCommandsPerPoll);
    }
}
