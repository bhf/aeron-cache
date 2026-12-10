package com.bhf.aeroncache.sse.handlers;

import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.sse.application.CacheSubscriptionRequestPublisher;
import lombok.extern.log4j.Log4j2;

/**
 * SSE subscription handlers for counter caches. Patch mode subscriptions are not permitted.
 */
@Log4j2
public class CountersSSERouteHandlers extends AbstractSSERouteHandlers {

    public CountersSSERouteHandlers(CacheSubscriptionRequestPublisher subscriptionService, WebGatewayMetrics metrics) {
        super(subscriptionService, false, "counters cache", metrics, "subscribeCounter", "subscribeCounters");
    }
}
