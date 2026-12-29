package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;

/**
 * A single cache stats record, decoupled from the cluster domain types.
 * <p>
 * A mutable carrier (rather than a record) so callers on the single response-writing thread can reuse
 * instances across batches via a {@link FlyweightList} instead of allocating one per stat. The all-args
 * constructor is retained for one-off construction and tests. Encoded onto the wire by
 * {@link GatewayResponseWriter#writeStats}.
 * <p>
 * Its ids, keys and values are Strings or reusables, held by reference until the frame is written.
 */
@Flyweight
public final class StatEntry {
    private Object cacheId;
    private long addedCount;
    private long removedCount;
    private long clearedCount;
    private long size;

    public StatEntry() {
    }

    public StatEntry(Object cacheId, long addedCount, long removedCount, long clearedCount, long size) {
        set(cacheId, addedCount, removedCount, clearedCount, size);
    }

    public void set(Object cacheId, long addedCount, long removedCount, long clearedCount, long size) {
        this.cacheId = cacheId;
        this.addedCount = addedCount;
        this.removedCount = removedCount;
        this.clearedCount = clearedCount;
        this.size = size;
    }

    public Object cacheId() {
        return cacheId;
    }

    public long addedCount() {
        return addedCount;
    }

    public long removedCount() {
        return removedCount;
    }

    public long clearedCount() {
        return clearedCount;
    }

    public long size() {
        return size;
    }
}
