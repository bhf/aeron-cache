package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.http.responses.SubscriptionAck;

/**
 * The serialization seam for the one-directional streaming gateways (streaming websocket and SSE), so their
 * JSON implementation can be swapped without touching the route handlers.
 *
 * <p>Both streaming edges push exactly two frames: the hot per-event {@link CacheUpdateEvent} delivered to
 * every subscriber, and the once-per-subscription {@link SubscriptionAck}. Two implementations exist, selected
 * by the {@code STREAM_JSON_IMPL} gateway environment variable (default {@code dsljson}): the hand-rolled
 * streaming-Jackson path ({@link JacksonStreamCodec}) the gateways have always used, and a dsl-json path
 * ({@link DslJsonStreamCodec}) built for the same allocation A/B the bidi gateway runs. Both are byte-for-byte
 * identical on the wire (pinned by the codec parity tests), so the only thing that varies between runs is the
 * allocation profile - the point of the comparison.</p>
 */
public interface StreamCodec {

    /** Encode the hot streamed cache-update frame to the UTF-8 JSON bytes to push to a subscriber. */
    byte[] encode(CacheUpdateEvent<?> event);

    /**
     * Encode the hot streamed cache-update frame from the fan-out {@link StreamingUpdate} flyweight, byte-for-byte
     * as {@link #encode(CacheUpdateEvent)} would for the same fields. This is the path the streaming gateways take
     * per subscriber; the flyweight memoizes the result so one mutation is serialized once across its subscribers.
     */
    byte[] encode(StreamingUpdate update);

    /** Encode the once-per-subscription acknowledgement frame to its UTF-8 JSON bytes. */
    byte[] encode(SubscriptionAck ack);
}
