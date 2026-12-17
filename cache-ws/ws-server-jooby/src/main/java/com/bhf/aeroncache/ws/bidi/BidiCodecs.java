package com.bhf.aeroncache.ws.bidi;

import lombok.extern.log4j.Log4j2;

/**
 * Chooses the bidi websocket codec implementation from the {@code BIDI_JSON_IMPL} environment variable, so an
 * allocation A/B can run the Jackson and dsl-json paths from one build on the same JVM and flags.
 *
 * <p>Values (case-insensitive): {@code dsljson} (default) selects {@link DslJsonBidiCodec}, which profiling
 * showed allocates far less than the hand-rolled streaming path (it reuses its reader/writer rather than
 * allocating Jackson's per-frame parser/generator/context objects); {@code jackson} selects
 * {@link JacksonBidiCodec}, the original path, kept as an explicit opt-out and the A/B baseline. An unset or
 * unrecognised value uses dsl-json. Both are byte-for-byte identical on the wire.</p>
 */
@Log4j2
public final class BidiCodecs {

    /** The environment variable naming the bidi codec implementation. */
    public static final String IMPL_ENV = "BIDI_JSON_IMPL";

    private BidiCodecs() {
    }

    /** Build the codec named by {@code BIDI_JSON_IMPL}, defaulting to the lower-allocation dsl-json path. */
    public static BidiCodec fromEnv() {
        final String impl = System.getenv(IMPL_ENV);
        if ("jackson".equalsIgnoreCase(impl)) {
            log.info("BIDI codec: jackson ({}=jackson)", IMPL_ENV);
            return new JacksonBidiCodec();
        }
        log.info("BIDI codec: dsl-json ({}={})", IMPL_ENV, impl == null ? "unset/default" : impl);
        return new DslJsonBidiCodec();
    }
}
