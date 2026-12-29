package com.bhf.aeroncache.http.encoding;

import com.bhf.aeroncache.http.handlers.DslJsonHttpRequestParser;
import com.bhf.aeroncache.http.handlers.HttpRequestParser;
import com.bhf.aeroncache.http.handlers.JacksonHttpRequestParser;

/**
 * Chooses the HTTP gateway's JSON codec implementation from the {@code HTTP_JSON_IMPL} environment variable, so
 * an allocation A/B can run the Jackson and dsl-json paths from one build on the same JVM and flags - the HTTP
 * sibling of the streaming gateways' {@code StreamCodecs} and the bidi gateway's {@code BidiCodecs}.
 *
 * <p>One variable selects both halves of the gateway's hot JSON path together: the inbound
 * {@link HttpRequestParser} and the outbound {@link HttpResponses}. Values (case-insensitive):
 * {@code dsljson} (default) selects the dsl-json arms, which reuse a per-thread reader/writer rather than
 * allocating Jackson's per-call databind machinery; {@code jackson} selects the original hand-rolled
 * streaming-Jackson arms, kept as an explicit opt-out and the A/B baseline. An unset or unrecognised value uses
 * dsl-json. Both arms write the same JSON, although Jackson escapes characters outside the
 * basic plane that dsl-json leaves as UTF-8, and are behaviourally identical on every realistic body.</p>
 */
public record HttpJsonCodecs(HttpRequestParser parser, HttpResponses responses) {

    /** The environment variable naming the HTTP codec implementation. */
    public static final String IMPL_ENV = "HTTP_JSON_IMPL";

    private static final System.Logger LOG = System.getLogger(HttpJsonCodecs.class.getName());

    /** Build the parser and writer named by {@code HTTP_JSON_IMPL}, defaulting to the dsl-json arms. */
    public static HttpJsonCodecs fromEnv() {
        final String impl = System.getenv(IMPL_ENV);
        if ("jackson".equalsIgnoreCase(impl)) {
            LOG.log(System.Logger.Level.INFO, "HTTP JSON codec: jackson (" + IMPL_ENV + "=jackson)");
            return new HttpJsonCodecs(new JacksonHttpRequestParser(), new JacksonHttpResponses());
        }
        LOG.log(System.Logger.Level.INFO,
                "HTTP JSON codec: dsl-json (" + IMPL_ENV + "=" + (impl == null ? "unset/default" : impl) + ")");
        return new HttpJsonCodecs(new DslJsonHttpRequestParser(), new DslJsonHttpResponses());
    }
}
