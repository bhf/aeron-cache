package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.ws.bidi.messages.BidiSubscribe;
import com.dslplatform.json.CompiledJson;

import java.util.List;

/**
 * A mutable, reusable carrier for an inbound bidi client frame, decoded by dsl-json's generated
 * {@code bind()} onto an existing instance so the decode adds no per-frame DTO allocation (a record would force
 * a fresh allocation through its canonical constructor; a mutable class gets a {@code bind} path instead).
 *
 * <p>{@link DslJsonBidiCodec} keeps one of these per thread and {@link #reset()}s it before every decode, then
 * maps the populated fields to the right sealed {@link com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage}.
 * The reset is mandatory: dsl-json's {@code bind} only writes fields that are present in the frame and leaves
 * the rest untouched, so without it a previous frame's values (e.g. a subscribe's {@code caches}) would leak
 * into the next. {@code op} is read as a raw string and resolved to {@code WsOp} during mapping, so an unknown
 * op raises the same {@code BidiProtocolException} the streaming codec does.</p>
 *
 * <p>Bulk frames are not represented here: their {@code operations} carry an external request type, and bulk is
 * off the profiled path, so {@link DslJsonBidiCodec} decodes them with Jackson. An {@code operations} field in
 * the frame is simply skipped as unknown during bind.</p>
 */
@CompiledJson
public final class BidiInboundFrame {

    public String type;
    public String op;
    public String correlationId;
    public String cacheId;
    public String key;
    public String value;
    public long ttl;
    public long counterValue;
    public boolean counters;
    public boolean sendSnapshot;
    public List<BidiSubscribe.CacheSelector> caches;

    /** Clear every field back to its default so a reused instance never leaks state across frames. */
    public void reset() {
        type = null;
        op = null;
        correlationId = null;
        cacheId = null;
        key = null;
        value = null;
        ttl = 0L;
        counterValue = 0L;
        counters = false;
        sendSnapshot = false;
        caches = null;
    }
}
