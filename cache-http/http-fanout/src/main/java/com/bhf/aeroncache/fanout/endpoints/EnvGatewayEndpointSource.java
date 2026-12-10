package com.bhf.aeroncache.fanout.endpoints;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * A {@link GatewayEndpointSource} backed by a comma-separated environment variable, mirroring how the
 * HTTP gateway itself reads {@code CLUSTER_ADDRESSES}. The list is resolved once at construction and
 * is stable for the life of the process, so {@link #endpoints()} is a cheap return of the cached list.
 *
 * <p>An optional fallback variable is consulted when the primary one is unset or blank, letting a
 * deployment that already sets {@code GATEWAY_ADDRESSES} serve gateway-info fan-out without also
 * setting {@code GATEWAY_INFO_ADDRESSES}.
 */
public final class EnvGatewayEndpointSource implements GatewayEndpointSource {

    private final List<String> endpoints;

    private EnvGatewayEndpointSource(List<String> endpoints) {
        this.endpoints = endpoints;
    }

    /**
     * Resolve endpoints from the process environment.
     *
     * @param primaryVar  the primary environment variable name, e.g. {@code GATEWAY_ADDRESSES}.
     * @param fallbackVar the variable consulted when {@code primaryVar} is unset or blank, or {@code null} for none.
     * @return the source.
     */
    public static EnvGatewayEndpointSource fromEnv(String primaryVar, String fallbackVar) {
        return fromEnv(System::getenv, primaryVar, fallbackVar);
    }

    /**
     * Resolve endpoints from an arbitrary environment lookup, for testing.
     *
     * @param env         the environment lookup.
     * @param primaryVar  the primary environment variable name.
     * @param fallbackVar the variable consulted when {@code primaryVar} is unset or blank, or {@code null} for none.
     * @return the source.
     */
    public static EnvGatewayEndpointSource fromEnv(Function<String, String> env, String primaryVar, String fallbackVar) {
        var raw = env.apply(primaryVar);
        if (isBlank(raw) && fallbackVar != null) {
            raw = env.apply(fallbackVar);
        }
        return new EnvGatewayEndpointSource(parse(raw));
    }

    @Override
    public List<String> endpoints() {
        return endpoints;
    }

    private static List<String> parse(String value) {
        if (isBlank(value)) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(EnvGatewayEndpointSource::normaliseBaseUrl)
                .toList();
    }

    /**
     * Normalise a gateway base URL: default the scheme to http and strip any trailing slash so it can
     * be concatenated with an absolute API path.
     *
     * @param raw the configured gateway address.
     * @return the normalised base URL.
     */
    static String normaliseBaseUrl(String raw) {
        var url = raw;
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
