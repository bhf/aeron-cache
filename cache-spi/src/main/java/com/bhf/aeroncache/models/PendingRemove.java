package com.bhf.aeroncache.models;

import lombok.Getter;

/**
 * An item due for removal when its timer fires. Reusable: a holder that has released one must not read it again.
 */
@Getter
public class PendingRemove<I extends Reusable, K extends Reusable> {
    private final CompoundCacheKey<I, K> cacheKey;
    private long timerCorrelationId;
    private long deadline;

    public PendingRemove(long timerCorrelationId, I cacheToRemoveOn, K keyToRemove, long deadline) {
        this.cacheKey = new CompoundCacheKey<>(cacheToRemoveOn, keyToRemove);
        this.timerCorrelationId = timerCorrelationId;
        this.deadline = deadline;
    }

    /** Describe another item, copying its cache id and key. Must not be called while {@link #getCacheKey()} is a map key. */
    public void set(long timerCorrelationId, I cacheToRemoveOn, K keyToRemove, long deadline) {
        cacheKey.getCacheId().copyFrom(cacheToRemoveOn);
        cacheKey.getKey().copyFrom(keyToRemove);
        this.timerCorrelationId = timerCorrelationId;
        this.deadline = deadline;
    }

    public I getCacheToRemoveOn() {
        return cacheKey.getCacheId();
    }

    public K getKeyToRemove() {
        return cacheKey.getKey();
    }

    @Override
    public String toString() {
        return "PendingRemove(timerCorrelationId=" + timerCorrelationId + ", cacheToRemoveOn=" + getCacheToRemoveOn()
                + ", keyToRemove=" + getKeyToRemove() + ", deadline=" + deadline + ")";
    }
}
