package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.gateway.application.GatewayIngressAgent;
import com.bhf.aeroncache.gateway.messages.GatewayBulkRequestDecoder;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.BytesCacheOperation;
import com.bhf.aeroncache.models.bulk.requests.CacheOperation;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * A reusable {@link CacheOperation} flyweight used by {@link GatewayIngressAgent} when decoding an inbound
 * bulk request. The agent keeps a growable list of these and rebuilds it in place on every bulk request,
 * so no {@code CacheOperationRequest} is allocated per operation. Instances never escape the ingress agent
 * thread: the request is encoded onward to the cluster synchronously before the next request is decoded,
 * and the shared encode path reads operations only through {@link CacheOperation}.
 * <p>
 * The ids, key and value are views straight over the inbound frame, so are only valid while that frame is being handled.
 * The String accessors decode them afresh on each call; the encode path uses the byte views instead.
 * <p>
 * This does not implement {@code Reusable} (and so is not held in a {@code ReusableObjectPool}) because
 * {@code CacheOperation#value()} returns the entry value, which would collide with {@code Reusable#value()}.
 * A straight indexed free-list is the simpler fit for a per-request clear-and-rebuild.
 */
@Flyweight
public class ReusableCacheOperation implements BytesCacheOperation {

    private BulkOperationType operationType = BulkOperationType.NONE;
    private long ttl;
    private long counterValue;
    private final UnsafeBuffer requestId = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer cacheId = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer key = new UnsafeBuffer(0, 0);
    private final UnsafeBuffer value = new UnsafeBuffer(0, 0);

    /**
     * Point this operation at the current entry of a bulk request frame.
     */
    public void wrap(BulkOperationType operationType, GatewayBulkRequestDecoder.OperationsDecoder operation) {
        this.operationType = operationType;
        this.ttl = operation.ttl();
        this.counterValue = operation.counterValue();
        // In the order the fields are encoded.
        operation.wrapRequestId(requestId);
        operation.wrapCacheId(cacheId);
        operation.wrapKey(key);
        operation.wrapValue(value);
    }

    @Override
    public BulkOperationType operationType() {
        return operationType;
    }

    @Override
    public long ttl() {
        return ttl;
    }

    @Override
    public long counterValue() {
        return counterValue;
    }

    @Override
    public DirectBuffer requestIdBytes() {
        return requestId;
    }

    @Override
    public DirectBuffer cacheIdBytes() {
        return cacheId;
    }

    @Override
    public DirectBuffer keyBytes() {
        return key;
    }

    @Override
    public DirectBuffer valueBytes() {
        return value;
    }

    @Override
    public String requestId() {
        return text(requestId);
    }

    @Override
    public String cacheId() {
        return text(cacheId);
    }

    @Override
    public String key() {
        return text(key);
    }

    @Override
    public String value() {
        return text(value);
    }

    private static String text(DirectBuffer view) {
        return view.getStringWithoutLengthUtf8(0, view.capacity());
    }
}
