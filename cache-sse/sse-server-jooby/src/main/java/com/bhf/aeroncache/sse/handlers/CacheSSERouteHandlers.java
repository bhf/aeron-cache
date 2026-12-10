package com.bhf.aeroncache.sse.handlers;

import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.sse.application.CacheSubscriptionRequestPublisher;
import lombok.extern.log4j.Log4j2;

/**
 * SSE subscription handlers for regular caches. Patch mode subscriptions are permitted.
 */
@Log4j2
public class CacheSSERouteHandlers extends AbstractSSERouteHandlers {

    public CacheSSERouteHandlers(CacheSubscriptionRequestPublisher subscriptionService, WebGatewayMetrics metrics) {
        super(subscriptionService, true, "cache", metrics, "subscribeCache", "subscribeCaches");
    }
}
