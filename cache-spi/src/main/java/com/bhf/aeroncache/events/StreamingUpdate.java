package com.bhf.aeroncache.events;

import java.util.function.Function;

/**
 * A cache update being fanned out to streaming subscribers: the update's flat fields plus a slot that memoizes
 * the encoded wire bytes, so one mutation delivered to N full-mode subscribers is serialized once rather than
 * once per subscriber.
 *
 * <p>Used as a flyweight. Fan-out runs on the single egress/dispatch thread (the same single-writer invariant
 * the near cache relies on), so the publisher reuses one instance across a dispatch's subscribers and across
 * successive mutations by calling {@link #set}, which clears the memoized encoding. Neither this holder nor the
 * fields it exposes escapes the synchronous {@code accept} of a subscriber: a transport subscriber takes the
 * freshly encoded {@code byte[]} (which it owns, so reuse of the flyweight cannot corrupt an in-flight async
 * send), the bidi path copies the fields into its own frame, and the near cache reads the value out. The
 * per-session hydration and snapshot-replay paths, which deliver distinct updates to a single subscriber and so
 * gain nothing from sharing, build fresh instances with {@link #of} instead of touching a shared flyweight.</p>
 *
 * <p>Not thread-safe by design: the memoized encoding needs no synchronization because only the dispatch thread
 * touches a given flyweight. Encoding reads the fields through {@link #encoded}; the cold databinding-fallback
 * path (a value type the streaming encoders cannot reproduce by hand, never reached in production) materialises
 * a {@link CacheUpdateEvent} via {@link #toEvent}.</p>
 */
public final class StreamingUpdate {

    private String cacheId;
    private CacheUpdateEvent.EventType eventType;
    private String itemKey;
    private Object itemValue;
    private String requestId;
    private byte[] encoded;

    /** A flyweight the dispatch thread resets per update with {@link #set}. */
    public StreamingUpdate() {
    }

    /** A fresh, one-shot update for the per-session hydration and replay paths, which do not reuse a flyweight. */
    public static StreamingUpdate of(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey,
                                     Object itemValue, String requestId) {
        return new StreamingUpdate().set(cacheId, eventType, itemKey, itemValue, requestId);
    }

    /**
     * Reset this flyweight to a new update, discarding any memoized encoding so the next {@link #encoded} call
     * re-serializes. Returns {@code this} so a caller can set and deliver in one expression.
     */
    public StreamingUpdate set(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey,
                               Object itemValue, String requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.itemKey = itemKey;
        this.itemValue = itemValue;
        this.requestId = requestId;
        this.encoded = null;
        return this;
    }

    public String cacheId() {
        return cacheId;
    }

    public CacheUpdateEvent.EventType eventType() {
        return eventType;
    }

    public String itemKey() {
        return itemKey;
    }

    public Object itemValue() {
        return itemValue;
    }

    public String requestId() {
        return requestId;
    }

    /**
     * Encode this update to its wire bytes, reusing the bytes produced by the first call for this update so a
     * mutation fanned out to many subscribers is serialized once. The encoder must be stable across calls on one
     * instance (a gateway chooses a single codec once), which the fan-out guarantees. The returned array is never
     * mutated here, so a subscriber may hand it straight to an async send.
     */
    public byte[] encoded(Function<StreamingUpdate, byte[]> encoder) {
        var bytes = encoded;
        if (bytes == null) {
            bytes = encoder.apply(this);
            encoded = bytes;
        }
        return bytes;
    }

    /** Materialise an immutable {@link CacheUpdateEvent} with this update's fields, for the cold databinding path. */
    public CacheUpdateEvent<Object> toEvent() {
        return new CacheUpdateEvent<>(cacheId, eventType, itemKey, itemValue, requestId);
    }
}
