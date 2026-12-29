package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A subscriber consumer that only receives events for the keys it subscribed to. A {@code null} or empty
 * key set denotes a whole-cache subscription.
 */
final class KeyFilteredConsumer implements IdentifiableConsumer<String, StreamingUpdate> {
    private final String sessionId;
    private final Set<String> keys;
    private final Consumer<StreamingUpdate> delegate;
    /** Whether full-value updates ridden from the warm copy are turned into {@code PATCH_ITEM} deltas. */
    private final boolean generatePatch;
    /** The keys as bytes, once an update has been matched by a byte key. */
    private Set<ReusableBytes> byteKeys;

    KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatePatch, Consumer<StreamingUpdate> delegate) {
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
    public void accept(StreamingUpdate event) {
        delegate.accept(event);
    }

    /**
     * @param key a String or a {@link Reusable} holding text.
     */
    boolean matches(Object key) {
        if (!isKeyed()) {
            return true;
        }
        return switch (key) {
            case null -> false;
            case ReusableBytes bytes -> byteKeys().contains(bytes);
            case Reusable<?> reusable -> keys.contains(String.valueOf(reusable.value()));
            default -> keys.contains(key.toString());
        };
    }

    private Set<ReusableBytes> byteKeys() {
        if (byteKeys == null) {
            var encoded = new HashSet<ReusableBytes>();
            for (var key : keys) {
                encoded.add(ReusableBytes.build(key));
            }
            byteKeys = encoded;
        }
        return byteKeys;
    }

    boolean isKeyed() {
        return keys != null && !keys.isEmpty();
    }

    boolean generatesPatch() {
        return generatePatch;
    }
}
