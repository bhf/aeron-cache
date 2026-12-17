package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.encoding.WsJsonEncoder;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * The gateway's original bidi codec: the hand-rolled streaming-Jackson path. Decoding goes through the
 * single-pass {@link BidiMessageCodec} parser; encoding through the {@link WsJsonEncoder} that streams the hot
 * flat frames and databinds the batched ones. This is the default and the baseline arm of the dsl-json A/B;
 * {@link DslJsonBidiCodec} is byte-identical to it.
 */
public final class JacksonBidiCodec implements BidiCodec {

    private final BidiMessageCodec codec = new BidiMessageCodec();
    private final WsJsonEncoder encoder = new WsJsonEncoder(new ObjectMapper());

    @Override
    public BidiClientMessage parse(byte[] json) {
        return codec.parse(json);
    }

    @Override
    public BidiClientMessage parse(String json) {
        return codec.parse(json);
    }

    @Override
    public byte[] encode(BidiServerMessage message) {
        try {
            return encoder.encode(message);
        } catch (IOException e) {
            throw new BidiProtocolException("Could not encode " + message.type() + " frame", e);
        }
    }
}
