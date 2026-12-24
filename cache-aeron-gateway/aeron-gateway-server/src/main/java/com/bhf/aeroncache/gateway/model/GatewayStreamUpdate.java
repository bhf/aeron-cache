package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;

/**
 * A reusable, gateway-local carrier for a single streaming cache update, replacing the immutable
 * {@link CacheUpdateEvent} record on the gateway's dispatch path.
 * <p>
 * A streaming update fans out to every subscriber of a cache, so allocating a {@code CacheUpdateEvent}
 * per subscriber (as the shared record path does) is the highest-frequency allocation in the gateway. The
 * shared record cannot itself be reused because ws/sse/near consumers retain it, but within the gateway an
 * update never escapes the single cluster egress thread: {@link GatewaySubscriptionPublisher} populates one
 * of these, hands it to each session's consumer, and each consumer encodes it to its response publication
 * synchronously before the next dispatch. A single instance per publisher, reused across subscribers and
 * across updates, is therefore safe and allocation-free.
 * <p>
 * Not thread safe: only ever touched by the cluster egress thread that owns its publisher.
 */
@Flyweight
public class GatewayStreamUpdate {

    private Reusable<?> cacheId;
    private CacheUpdateEvent.EventType eventType;
    private Reusable<?> key;
    private Object value;
    private final RequestId requestId = new RequestId();

    /**
     * Populate this update in place from a cluster-egress result whose requestId is a reusable flyweight (the hot
     * fan-out path): the requestId's bytes are copied into this carrier's own {@link RequestId} so the source may be
     * reused immediately. The {@code cacheId} and {@code key} are held by reference - they stay valid for the
     * synchronous fan-out, during which each subscriber encodes or copies them before the next dispatch.
     */
    public void set(Reusable<?> cacheId, CacheUpdateEvent.EventType eventType, Reusable<?> key, Object value, RequestId requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.key = key;
        this.value = value;
        if (requestId == null) {
            this.requestId.setRequestId("");
        } else {
            this.requestId.copyFrom(requestId);
        }
    }

    /**
     * Populate this update in place from a String requestId (the subscribe/replay paths, whose correlation id is a
     * plain String rather than a decoded flyweight).
     */
    public void set(Reusable<?> cacheId, CacheUpdateEvent.EventType eventType, Reusable<?> key, Object value, String requestId) {
        this.cacheId = cacheId;
        this.eventType = eventType;
        this.key = key;
        this.value = value;
        this.requestId.setRequestId(requestId);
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
