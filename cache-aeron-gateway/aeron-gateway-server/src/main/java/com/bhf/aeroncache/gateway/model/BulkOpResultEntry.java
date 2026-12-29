package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.results.CacheOperationStatus;

/**
 * A single bulk operation result, decoupled from the cluster domain types.
 * <p>
 * Mutable so response-side callers can reuse instances across batches via a {@link FlyweightList}; see
 * {@link StatEntry}. Encoded onto the wire by {@link GatewayResponseWriter#writeBulkResponse}.
 * <p>
 * Its cache id, key and value are Strings or reusables; all fields are held by reference until the frame is written.
 */
@Flyweight
public final class BulkOpResultEntry {
    private CacheOperationStatus status;
    private RequestId requestId;
    private Object cacheId;
    private Object key;
    private Object value;

    public BulkOpResultEntry() {
    }

    public BulkOpResultEntry(CacheOperationStatus status, RequestId requestId, Object cacheId, Object key, Object value) {
        set(status, requestId, cacheId, key, value);
    }

    public void set(CacheOperationStatus status, RequestId requestId, Object cacheId, Object key, Object value) {
        this.status = status;
        this.requestId = requestId;
        this.cacheId = cacheId;
        this.key = key;
        this.value = value;
    }

    public CacheOperationStatus status() {
        return status;
    }

    public RequestId requestId() {
        return requestId;
    }

    public Object cacheId() {
        return cacheId;
    }

    public Object key() {
        return key;
    }

    public Object value() {
        return value;
    }
}
