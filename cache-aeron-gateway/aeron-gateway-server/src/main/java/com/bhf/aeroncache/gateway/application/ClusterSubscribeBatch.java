package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.models.requests.SubscriptionMode;

import java.util.ArrayList;
import java.util.List;

/** The {@code (cacheId, key, mode)} combinations to send in one cluster subscribe, as parallel lists. */
record ClusterSubscribeBatch(List<String> cacheIds, List<String> keys, List<SubscriptionMode> modes) {

    ClusterSubscribeBatch() {
        this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    void add(String cacheId, String key, SubscriptionMode mode) {
        cacheIds.add(cacheId);
        keys.add(key);
        modes.add(mode);
    }

    boolean isEmpty() {
        return cacheIds.isEmpty();
    }
}
