package com.bhf.aeroncache.models.results;

import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.pool.DequeReusableObjectPool;
import com.bhf.aeroncache.pool.ReusableObjectPool;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class BulkCacheOpsResult <I extends Reusable, K extends Reusable, V extends Reusable> implements Reusable<BulkCacheOpsResult<I,K,V>>{

    private static final int OPERATION_RESULT_POOL_INITIAL_SIZE = 16;

    @Getter
    final List<CacheOperationResultDetails<I,K,V>> operations = new ArrayList<>();
    final RequestId requestId = new RequestId();
    private final RequestId operationRequestId = new RequestId();
    @Getter
    @Setter
    boolean endOfBatch = true;
    final Supplier<I> indexSupplier;
    final Supplier<K> keySupplier;
    final Supplier<V> valueSupplier;

    private final ReusableObjectPool<CacheOperationResultDetails<I, K, V>> operationPool;

    /**
     * Create a bulk result flyweight backed by a pool that reuses the operation result instances
     * gathered while building the response.
     *
     * @param indexSupplier Factory for cache id instances.
     * @param keySupplier   Factory for key instances.
     * @param valueSupplier Factory for value instances.
     */
    public BulkCacheOpsResult(final Supplier<I> indexSupplier, final Supplier<K> keySupplier, final Supplier<V> valueSupplier) {
        this.indexSupplier = indexSupplier;
        this.keySupplier = keySupplier;
        this.valueSupplier = valueSupplier;
        this.operationPool = new DequeReusableObjectPool<>(
                () -> new CacheOperationResultDetails<>(indexSupplier, keySupplier, valueSupplier),
                OPERATION_RESULT_POOL_INITIAL_SIZE, true);
    }

    public RequestId requestId() {
        return requestId;
    }

    public String getRequestId(){
        return requestId.getRequestId();
    }

    public void setRequestId(String requestId) {
        this.requestId.setRequestId(requestId);
    }

    @Override
    public void clear() {
        requestId.clear();
        recycle();
        endOfBatch = true;
    }

    private void recycle() {
        for (CacheOperationResultDetails<I, K, V> operation : operations) {
            operationPool.release(operation);
        }
        operations.clear();
    }

    /**
     * Recycle the accumulated operation results back to the pool and clear the operations list, while
     * leaving the request id and end-of-batch flag untouched. Used when a bulk response is published in
     * chunks: each chunk is encoded and sent, then the gathered results are released so the flyweight can
     * accumulate the next chunk without re-sending earlier operations.
     */
    public void clearOperations() {
        recycle();
    }

    @Override
    public void copyFrom(BulkCacheOpsResult<I, K, V> source) {
        this.requestId.copyFrom(source.requestId);
        this.operations.addAll(source.operations);
        this.endOfBatch = source.endOfBatch;
    }

    @Override
    public void copyFrom(Reusable<BulkCacheOpsResult<I, K, V>> source) {
        this.copyFrom(source.value());
    }

    @Override
    public BulkCacheOpsResult<I, K, V> value() {
        return this;
    }

    /**
     * Acquire a cleared operation result from the pool and populate the fields common to every bulk
     * operation: the operation status, request id and cache id.
     */
    private CacheOperationResultDetails<I, K, V> acquireResult(CacheOperationStatus operationStatus, RequestId requestId, I cacheId) {
        var cacheOpResult = operationPool.acquire();
        cacheOpResult.requestId().copyFrom(requestId);
        cacheOpResult.getCacheId().copyFrom(cacheId);
        cacheOpResult.operationStatus = operationStatus;
        return cacheOpResult;
    }

    /**
     * Add the result of a cache-level operation (create, clear, delete) that carries no key or value.
     */
    public void addResult(CacheOperationStatus operationStatus, RequestId requestId, I cacheId) {
        operations.add(acquireResult(operationStatus, requestId, cacheId));
    }

    /**
     * Add the result of a keyed operation (add, remove, patch, cancel, counter ops) that carries no value.
     */
    public void addResult(CacheOperationStatus operationStatus, RequestId requestId, I cacheId, K key) {
        var cacheOpResult = acquireResult(operationStatus, requestId, cacheId);
        cacheOpResult.getKey().copyFrom(key);
        operations.add(cacheOpResult);
    }

    /**
     * Add the result of a keyed read operation, whose value may be null. The bulk result has a single (text) value
     * type, so a counter's value is carried as its decimal text.
     */
    public void addResult(CacheOperationStatus operationStatus, RequestId requestId, I cacheId, K key, Reusable value) {
        var cacheOpResult = acquireResult(operationStatus, requestId, cacheId);
        cacheOpResult.getKey().copyFrom(key);
        if (value instanceof ReusableLong counter) {
            if (counter.value() != null) {
                ((TextValue) cacheOpResult.getValue()).fromLong(counter.longValue());
            }
        } else if (value != null && value.value() != null) {
            cacheOpResult.getValue().copyFrom(value);
        }
        operations.add(cacheOpResult);
    }

    public void addOperationResult(CacheOperationStatus cacheOperationStatus, String requestId, I cacheId, K key, V value) {
        operationRequestId.setRequestId(requestId);
        addOperationResult(cacheOperationStatus, operationRequestId, cacheId, key, value);
    }

    public void addOperationResult(CacheOperationStatus cacheOperationStatus, RequestId requestId, I cacheId, K key, V value) {
        var cacheOpResult = acquireResult(cacheOperationStatus, requestId, cacheId);
        cacheOpResult.getKey().copyFrom(key);
        cacheOpResult.getValue().copyFrom(value);
        operations.add(cacheOpResult);
    }
}
