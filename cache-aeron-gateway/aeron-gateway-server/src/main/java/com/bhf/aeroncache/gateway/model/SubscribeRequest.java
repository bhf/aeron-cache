package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.models.requests.SubscriptionMode;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** What a session asked to subscribe to; {@code keys} is parallel to {@code cacheIds}, or {@code null}. */
public record SubscribeRequest(List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                        String requestId) {

    public boolean isKeyed() {
        return keys != null;
    }

    public boolean isWholeCacheFull() {
        return keys == null && mode == SubscriptionMode.FULL;
    }

    public boolean generatesPatch() {
        return mode == SubscriptionMode.PATCH;
    }

    public Set<String> distinctCaches() {
        return new LinkedHashSet<>(cacheIds);
    }

    public SubscribeRequest wholeCacheFull(List<String> caches) {
        return new SubscribeRequest(caches, null, SubscriptionMode.FULL, sessionId, requestId);
    }
}
