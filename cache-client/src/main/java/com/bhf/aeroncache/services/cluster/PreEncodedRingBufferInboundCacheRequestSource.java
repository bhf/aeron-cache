package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.services.InboundCacheRequestSource;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.ringbuffer.RingBuffer;

/**
 * An {@link InboundCacheRequestSource} which reads messages already encoded in the format the cluster expects
 * from a {@link RingBuffer} and offers them straight to the {@link AeronCache}.
 */
public class PreEncodedRingBufferInboundCacheRequestSource implements InboundCacheRequestSource {

    private final RingBuffer rb;
    private final MessageHandler handler;

    public PreEncodedRingBufferInboundCacheRequestSource(RingBuffer rb, AeronCache cluster) {
        this.rb = rb;
        this.handler = (msgTypeId, buffer, index, length) -> cluster.offer(buffer, index, length);
    }

    @Override
    public int poll() {
        return rb.read(handler);
    }
}
