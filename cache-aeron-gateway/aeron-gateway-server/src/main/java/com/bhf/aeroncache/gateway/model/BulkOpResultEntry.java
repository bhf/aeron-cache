package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.gateway.codec.GatewayResponseWriter;
import com.bhf.aeroncache.models.results.CacheOperationStatus;

/**
 * A single bulk operation result, decoupled from the cluster domain types.
 * <p>
 * Mutable so response-side callers can reuse instances across batches via a {@link FlyweightList}; see
 * {@link StatEntry}. Encoded onto the wire by {@link GatewayResponseWriter#writeBulkResponse}.
 */
@Flyweight
public final class BulkOpResultEntry {
    private CacheOperationStatus status;
    private String requestId;
    private String cacheId;
    private String key;
    private String value;

    public BulkOpResultEntry() {
    }

    public BulkOpResultEntry(CacheOperationStatus status, String requestId, String cacheId, String key, String value) {
        set(status, requestId, cacheId, key, value);
    }

    public void set(CacheOperationStatus status, String requestId, String cacheId, String key, String value) {
        this.status = status;
        this.requestId = requestId;
        this.cacheId = cacheId;
        this.key = key;
        this.value = value;
    }

    public CacheOperationStatus status() {
        return status;
    }

    public String requestId() {
        return requestId;
    }

    public String cacheId() {
        return cacheId;
    }

    public String key() {
        return key;
    }

    public String value() {
        return value;
    }
}
