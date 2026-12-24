package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;
import com.bhf.aeroncache.types.ReusableBytes;

import java.util.Set;
import java.util.function.Consumer;

/**
 * One session's subscriber to one cache, receiving only the keys it asked for ({@code null}/empty keys means the
 * whole cache). Keys are held byte-backed so a live update matches by content without decoding its key to a String.
 */
public record KeyFilteredConsumer(String sessionId, Set<ReusableBytes> keys, boolean generatesPatch,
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

    /** Whether this subscriber wants an update for {@code key}: always for a whole-cache subscriber, else only its keys. */
    public boolean matches(Reusable<?> key) {
        return !isKeyed() || (key instanceof ReusableBytes bytes && keys.contains(bytes));
    }
}
