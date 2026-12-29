package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;

/**
 * A single pending TTL removal timer, decoupled from the cluster domain types.
 * <p>
 * Mutable so response-side callers can reuse instances across batches via a {@link FlyweightList}; see
 * {@link StatEntry}. Encoded onto the wire by {@link GatewayResponseWriter#writeTimers}.
 * <p>
 * Its ids, keys and values are Strings or reusables, held by reference until the frame is written.
 */
@Flyweight
public final class TimerEntry {
    private String timerType;
    private Object cacheId;
    private Object key;
    private long deadline;

    public TimerEntry() {
    }

    public TimerEntry(String timerType, Object cacheId, Object key, long deadline) {
        set(timerType, cacheId, key, deadline);
    }

    public void set(String timerType, Object cacheId, Object key, long deadline) {
        this.timerType = timerType;
        this.cacheId = cacheId;
        this.key = key;
        this.deadline = deadline;
    }

    public String timerType() {
        return timerType;
    }

    public Object cacheId() {
        return cacheId;
    }

    public Object key() {
        return key;
    }

    public long deadline() {
        return deadline;
    }
}
