package com.bhf.aeroncache.services.cache;

import io.aeron.cluster.client.EgressListener;
import lombok.extern.log4j.Log4j2;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.ringbuffer.RingBuffer;

/**
 * Drains raw egress response messages from the ring buffer filled by a
 * {@link RingBufferAeronCacheClusterListener} and decodes them on the cache client agent thread via a
 * delegate {@link EgressListener} (the normal {@link AeronCacheClusterListener} decode path).
 * <p>
 * The raw-copy listener runs on the egress poll, so only the SBE payload (template id preserved) reaches the
 * ring buffer; the cluster session id, timestamp and {@code Header} are not carried, and the decode path does
 * not use them, so zero/{@code null} placeholders are passed through.
 */
@Log4j2
public class ResponseRingBufferSource {

    private final RingBuffer responseRingBuffer;
    private final EgressListener decoder;
    private final int maxMessagesPerPoll;
    private final MessageHandler handler = this::onMessage;

    /**
     * @param responseRingBuffer  the ring buffer fed by the egress listener.
     * @param decoder             the decoding egress listener whose {@code onMessage} resolves observers and
     *                            feeds the near cache.
     * @param maxMessagesPerPoll  the most response messages to decode per poll, bounding per-cycle work.
     */
    public ResponseRingBufferSource(RingBuffer responseRingBuffer, EgressListener decoder, int maxMessagesPerPoll) {
        this.responseRingBuffer = responseRingBuffer;
        this.decoder = decoder;
        this.maxMessagesPerPoll = maxMessagesPerPoll;
    }

    /**
     * Decode up to {@code maxMessagesPerPoll} pending response messages.
     *
     * @return the number of messages decoded.
     */
    public int poll() {
        return responseRingBuffer.read(handler, maxMessagesPerPoll);
    }

    private void onMessage(int msgTypeId, org.agrona.MutableDirectBuffer buffer, int index, int length) {
        if (msgTypeId != RingBufferAeronCacheClusterListener.MSG_TYPE_ID) {
            log.warn("Dropping response ring buffer message with unexpected type id {}", msgTypeId);
            return;
        }
        decoder.onMessage(0L, 0L, buffer, index, length, null);
    }
}
