package com.bhf.aeroncache.encoding;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.http.responses.SubscriptionAck;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * The streaming gateways' original codec: the hand-rolled streaming-Jackson path. The hot cache-update frame
 * goes through the shared {@link CacheUpdateEventEncoder} (which streams the flat record and databinds a
 * non-streamable value), and the cold subscription ack is databound by a plain {@link ObjectMapper} - exactly
 * what {@code AbstractWsRouteHandlers} and {@code AbstractSSERouteHandlers} did inline before the seam. This is
 * the baseline arm of the dsl-json A/B; {@link DslJsonStreamCodec} is byte-identical to it.
 */
public final class JacksonStreamCodec implements StreamCodec {

    private final ObjectMapper mapper = new ObjectMapper();
    private final CacheUpdateEventEncoder eventEncoder = new CacheUpdateEventEncoder(mapper);

    @Override
    public byte[] encode(CacheUpdateEvent<?> event) {
        try {
            return eventEncoder.encode(event);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode cache update event", e);
        }
    }

    @Override
    public byte[] encode(StreamingUpdate update) {
        try {
            return eventEncoder.encode(update);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode cache update event", e);
        }
    }

    @Override
    public byte[] encode(SubscriptionAck ack) {
        try {
            return mapper.writeValueAsBytes(ack);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not encode subscription ack", e);
        }
    }
}
