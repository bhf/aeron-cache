package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.models.requests.SubscriptionMode;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** What a session asked to subscribe to; {@code keys} is parallel to {@code cacheIds}, or {@code null}. */
record SubscribeRequest(List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                        String requestId) {

    boolean isKeyed() {
        return keys != null;
    }

    boolean isWholeCacheFull() {
        return keys == null && mode == SubscriptionMode.FULL;
    }

    boolean generatesPatch() {
        return mode == SubscriptionMode.PATCH;
    }

    Set<String> distinctCaches() {
        return new LinkedHashSet<>(cacheIds);
    }

    SubscribeRequest wholeCacheFull(List<String> caches) {
        return new SubscribeRequest(caches, null, SubscriptionMode.FULL, sessionId, requestId);
    }
}
