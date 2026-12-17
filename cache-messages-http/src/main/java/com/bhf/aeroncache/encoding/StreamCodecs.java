package com.bhf.aeroncache.encoding;

/**
 * Chooses the streaming codec implementation from the {@code STREAM_JSON_IMPL} environment variable, so an
 * allocation A/B can run the Jackson and dsl-json paths from one build on the same JVM and flags - the sibling
 * of the bidi gateway's {@code BidiCodecs}.
 *
 * <p>Values (case-insensitive): {@code dsljson} (default) selects {@link DslJsonStreamCodec}, which reuses its
 * writer rather than allocating Jackson's per-frame generator/context objects; {@code jackson} selects
 * {@link JacksonStreamCodec}, the original path, kept as an explicit opt-out and the A/B baseline. An unset or
 * unrecognised value uses dsl-json. Both are byte-for-byte identical on the wire.</p>
 */
public final class StreamCodecs {

    /** The environment variable naming the streaming codec implementation. */
    public static final String IMPL_ENV = "STREAM_JSON_IMPL";

    private static final System.Logger LOG = System.getLogger(StreamCodecs.class.getName());

    private StreamCodecs() {
    }

    /** Build the codec named by {@code STREAM_JSON_IMPL}, defaulting to the lower-allocation dsl-json path. */
    public static StreamCodec fromEnv() {
        final String impl = System.getenv(IMPL_ENV);
        if ("jackson".equalsIgnoreCase(impl)) {
            LOG.log(System.Logger.Level.INFO, "Stream codec: jackson (" + IMPL_ENV + "=jackson)");
            return new JacksonStreamCodec();
        }
        LOG.log(System.Logger.Level.INFO,
                "Stream codec: dsl-json (" + IMPL_ENV + "=" + (impl == null ? "unset/default" : impl) + ")");
        return new DslJsonStreamCodec();
    }
}
