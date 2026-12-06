package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;

import java.util.Set;
import java.util.function.Consumer;

/**
 * One session's subscriber to one cache, receiving only the keys it asked for ({@code null} keys means the
 * whole cache). A patch-generating subscriber rides the warm copy and is sent merge-patch deltas computed
 * locally rather than whole values.
 */
public record KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatesPatch,
                           Consumer<GatewayStreamUpdate> delegate)
        implements IdentifiableConsumer<String, GatewayStreamUpdate> {

    @Override
    public String getId() {
        return sessionId;
    }

    @Override
    public void accept(GatewayStreamUpdate update) {
        delegate.accept(update);
    }

    public boolean isKeyed() {
        return keys != null && !keys.isEmpty();
    }

    public boolean matches(String key) {
        return !isKeyed() || (key != null && keys.contains(key));
    }
}
