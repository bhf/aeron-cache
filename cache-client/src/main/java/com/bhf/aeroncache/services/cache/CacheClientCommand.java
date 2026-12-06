package com.bhf.aeroncache.services.cache;

/**
 * A deferred inbound cache request, built on a caller thread (e.g. a web gateway worker) and executed later
 * on the single cache client agent thread.
 * <p>
 * Routing inbound requests through a queue of these commands is what lets the agent be the only thread that
 * touches the request/response observers and the near cache layer, so those can be single threaded. A command
 * typically captures the request parameters plus the result {@link java.util.function.Consumer}, and on
 * execution registers the observer and publishes the request to the cluster.
 */
@FunctionalInterface
public interface CacheClientCommand {

    /**
     * Execute the deferred request. Always invoked on the cache client agent thread.
     */
    void execute();
}
