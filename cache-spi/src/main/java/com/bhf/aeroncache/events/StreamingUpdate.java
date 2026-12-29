package com.bhf.aeroncache.events;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;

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
 * send) and the near cache reads the value out.
 *
 * <p>The fields are held as they were decoded: Strings, or {@link Reusable}s that are only valid until the subscriber
 * returns. An encoder that can write them as they are reads the {@code raw} accessors. The others give text, decoding
 * it on first use.
 *
 * <p>Not thread-safe by design: the memoized encoding needs no synchronization because only the dispatch thread
 * touches a given flyweight. Encoding reads the fields through {@link #encoded}; the cold databinding-fallback
 * path (a value type the streaming encoders cannot reproduce by hand, never reached in production) materialises
 * a {@link CacheUpdateEvent} via {@link #toEvent}.</p>
 */
public final class StreamingUpdate {

    private Object cacheId;
    private CacheUpdateEvent.EventType eventType;
    private Object itemKey;
    private Object itemValue;
    private Object requestId;
    private byte[] encoded;
    private Function<StreamingUpdate, byte[]> encodedBy;

    /** A flyweight the dispatch thread resets per update with {@link #set}. */
    public StreamingUpdate() {
    }

    /** A fresh, one-shot update. */
    public static StreamingUpdate of(Object cacheId, CacheUpdateEvent.EventType eventType, Object itemKey,
                                     Object itemValue, Object requestId) {
        return new StreamingUpdate().set(cacheId, eventType, itemKey, itemValue, requestId);
    }

    /**
     * Reset this flyweight to a new update, discarding any memoized encoding so the next {@link #encoded} call
     * re-serializes. Returns {@code this} so a caller can set and deliver in one expression.
     *
     * @param cacheId   a String or a {@link Reusable} holding text.
     * @param itemKey   a String or a {@link Reusable} holding text, or {@code null} for a whole-cache event.
     * @param itemValue a String, a number or a {@link Reusable} holding either, or {@code null} if there is none.
     * @param requestId a String or a {@link RequestId}.
     */
    public StreamingUpdate set(Object cacheId, CacheUpdateEvent.EventType eventType, Object itemKey,
                               Object itemValue, Object requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.itemKey = itemKey;
        this.itemValue = itemValue;
        this.requestId = requestId;
        this.encoded = null;
        this.encodedBy = null;
        return this;
    }

    public String cacheId() {
        final String text = text(cacheId);
        cacheId = text;
        return text;
    }

    public CacheUpdateEvent.EventType eventType() {
        return eventType;
    }

    public String itemKey() {
        final String text = text(itemKey);
        itemKey = text;
        return text;
    }

    /** The value as a String for text, or a number for a counter. */
    public Object itemValue() {
        if (itemValue instanceof Reusable<?> reusable) {
            itemValue = reusable instanceof TextValue text ? text.asText() : reusable.value();
        }
        return itemValue;
    }

    public String requestId() {
        final String text = text(requestId);
        requestId = text;
        return text;
    }

    public Object rawCacheId() {
        return cacheId;
    }

    public Object rawItemKey() {
        return itemKey;
    }

    public Object rawItemValue() {
        return itemValue;
    }

    public Object rawRequestId() {
        return requestId;
    }

    /**
     * Encode this update to its wire bytes, reusing the bytes produced by the last call with the same encoder so a
     * mutation fanned out to many subscribers is serialized once. Pass the same encoder instance for each subscriber,
     * not a new method reference. The returned array is never mutated here, so a subscriber may hand it straight to an
     * async send.
     */
    public byte[] encoded(Function<StreamingUpdate, byte[]> encoder) {
        if (encoded == null || encodedBy != encoder) {
            encoded = encoder.apply(this);
            encodedBy = encoder;
        }
        return encoded;
    }

    /** Materialise an immutable {@link CacheUpdateEvent} with this update's fields, for the cold databinding path. */
    public CacheUpdateEvent<Object> toEvent() {
        return new CacheUpdateEvent<>(cacheId(), eventType, itemKey(), itemValue(), requestId());
    }

    private static String text(Object field) {
        return switch (field) {
            case null -> null;
            case String text -> text;
            case TextValue text -> text.asText();
            case RequestId id -> id.getRequestId();
            case Reusable<?> reusable -> String.valueOf(reusable.value());
            default -> field.toString();
        };
    }
}
