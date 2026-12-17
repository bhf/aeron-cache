package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;

/**
 * The (de)serialization seam for the bidirectional websocket protocol, so the gateway's JSON implementation can
 * be swapped without touching the route handler.
 *
 * <p>Two implementations exist, selected by the {@code BIDI_JSON_IMPL} gateway environment variable (default
 * {@code jackson}): the hand-rolled streaming-Jackson path the gateway has always used, and a dsl-json path
 * built for an allocation A/B. Both are byte-for-byte identical on the wire (pinned by the codec parity tests),
 * so the only thing that varies between runs is the allocation profile - the point of the comparison.</p>
 */
public interface BidiCodec {

    /** Decode an inbound client frame from its raw UTF-8 bytes. */
    BidiClientMessage parse(byte[] json);

    /** Decode an inbound client frame from its text form (fallback when the transport does not expose bytes). */
    BidiClientMessage parse(String json);

    /** Encode an outbound server frame to the UTF-8 JSON bytes to send on the websocket. */
    byte[] encode(BidiServerMessage message);
}
