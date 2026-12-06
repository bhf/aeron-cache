package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.models.requests.SubscriptionMode;

import java.util.ArrayList;
import java.util.List;

/** The {@code (cacheId, key, mode)} combinations to send in one cluster subscribe, as parallel lists. */
public record ClusterSubscribeBatch(List<String> cacheIds, List<String> keys, List<SubscriptionMode> modes) {

    public ClusterSubscribeBatch() {
        this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    public void add(String cacheId, String key, SubscriptionMode mode) {
        cacheIds.add(cacheId);
        keys.add(key);
        modes.add(mode);
    }

    public boolean isEmpty() {
        return cacheIds.isEmpty();
    }
}
