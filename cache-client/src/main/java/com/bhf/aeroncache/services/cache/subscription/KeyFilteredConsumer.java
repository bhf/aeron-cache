package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;

import java.util.Set;
import java.util.function.Consumer;

/**
 * A subscriber consumer that only receives events for the keys it subscribed to. A {@code null} or empty
 * key set denotes a whole-cache subscription.
 */
final class KeyFilteredConsumer implements IdentifiableConsumer<String, CacheUpdateEvent> {
    private final String sessionId;
    private final Set<String> keys;
    private final Consumer<CacheUpdateEvent> delegate;
    /** Whether full-value updates ridden from the warm copy are turned into {@code PATCH_ITEM} deltas. */
    private final boolean generatePatch;

    KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatePatch, Consumer<CacheUpdateEvent> delegate) {
        this.sessionId = sessionId;
        this.keys = keys;
        this.generatePatch = generatePatch;
        this.delegate = delegate;
    }

    @Override
    public String getId() {
        return sessionId;
    }

    @Override
    public void accept(CacheUpdateEvent event) {
        delegate.accept(event);
    }

    boolean matches(String key) {
        return keys == null || keys.isEmpty() || (key != null && keys.contains(key));
    }

    boolean isKeyed() {
        return keys != null && !keys.isEmpty();
    }

    boolean generatesPatch() {
        return generatePatch;
    }
}
