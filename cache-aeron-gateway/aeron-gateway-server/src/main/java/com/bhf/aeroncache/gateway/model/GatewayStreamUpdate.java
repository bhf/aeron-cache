package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;

/**
 * A reusable, gateway-local carrier for a single streaming cache update, reused across subscribers and updates
 * instead of allocating a {@link CacheUpdateEvent} per subscriber on the fan-out path. One instance per publisher;
 * not thread safe - only ever touched by the cluster egress thread that owns it, which encodes each subscriber's
 * frame synchronously before the next dispatch.
 */
@Flyweight
public class GatewayStreamUpdate {

    private Reusable<?> cacheId;
    private CacheUpdateEvent.EventType eventType;
    private Reusable<?> key;
    private Object value;
    private final RequestId requestId = new RequestId();
    /** The String the requestId was set from, so a snapshot's many updates encode theirs once. Null if set from bytes. */
    private String requestIdText;

    /** Populate from a result flyweight: the requestId's bytes are copied in so the source may be reused; cacheId/key held by reference. */
    public void set(Reusable<?> cacheId, CacheUpdateEvent.EventType eventType, Reusable<?> key, Object value, RequestId requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.key = key;
        this.value = value;
        this.requestIdText = null;
        if (requestId == null) {
            this.requestId.setRequestId("");
        } else {
            this.requestId.copyFrom(requestId);
        }
    }

    public void set(Reusable<?> cacheId, CacheUpdateEvent.EventType eventType, Reusable<?> key, Object value, String requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.key = key;
        this.value = value;
        if (requestId == null || !requestId.equals(requestIdText)) {
            this.requestId.setRequestId(requestId);
            this.requestIdText = requestId;
        }
    }

    public Reusable<?> cacheId() {
        return cacheId;
    }

    public CacheUpdateEvent.EventType eventType() {
        return eventType;
    }

    public Reusable<?> key() {
        return key;
    }

    public Object value() {
        return value;
    }

    public RequestId requestId() {
        return requestId;
    }
}
