package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;
import com.bhf.aeroncache.types.ReusableBytes;

import java.util.Set;
import java.util.function.Consumer;

/**
 * One session's subscriber to one cache, receiving only the keys it asked for ({@code null}/empty keys means the
 * whole cache). A patch-generating subscriber rides the warm copy and is sent merge-patch deltas computed
 * locally rather than whole values.
 *
 * <p>The subscribed keys are held byte-backed ({@link ReusableBytes}) so a live update can be matched against them
 * directly from its result's byte-backed key, without decoding the key to a String on every update.</p>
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

    /**
     * Whether this subscriber wants an update for {@code key}: always for a whole-cache subscriber, otherwise only
     * when the (byte-backed) key is one it asked for. A non-byte-backed or {@code null} key never matches a keyed
     * subscriber.
     */
    public boolean matches(Reusable<?> key) {
        return !isKeyed() || (key instanceof ReusableBytes bytes && keys.contains(bytes));
    }
}
