package com.bhf.aeroncache.services;

/**
 * A source of inbound client cache requests which, when polled on the client agent thread,
 * forwards any pending requests on to the cluster.
 */
public interface InboundCacheRequestSource {

    /**
     * Process any pending inbound requests.
     *
     * @return the number of requests processed.
     */
    int poll();
}
