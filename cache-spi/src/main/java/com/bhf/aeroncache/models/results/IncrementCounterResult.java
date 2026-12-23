package com.bhf.aeroncache.models.results;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@RequiredArgsConstructor
@Flyweight
public class IncrementCounterResult<I extends Reusable, K extends Reusable> implements Reusable<IncrementCounterResult<I, K>> {

    final I cacheId;
    final K key;
    final RequestId requestId = new RequestId();
    CacheOperationStatus status = CacheOperationStatus.NONE;
    long counterValue;

    /** The requestId flyweight itself (byte- or String-backed), for zero-copy correlation without
     * materialising the id as a String. See {@link com.bhf.aeroncache.models.RequestId}. */
    public RequestId requestId() {
        return requestId;
    }

    public String getRequestId() {
        return requestId.getRequestId();
    }

    public void setRequestId(String requestId) {
        this.requestId.setRequestId(requestId);
    }

    @Override
    public void clear() {
        key.clear();
        cacheId.clear();
        requestId.clear();
        status = CacheOperationStatus.NONE;
        counterValue = 0;
    }

    @Override
    public void copyFrom(IncrementCounterResult<I, K> source) {
        this.key.copyFrom(source.key);
        this.cacheId.copyFrom(source.cacheId);
        this.requestId.copyFrom(source.requestId);
        this.status = source.status;
        this.counterValue = source.getCounterValue();
    }

    @Override
    public void copyFrom(Reusable<IncrementCounterResult<I, K>> source) {
        this.copyFrom(source.value());
    }

    @Override
    public IncrementCounterResult<I, K> value() {
        return this;
    }
}
