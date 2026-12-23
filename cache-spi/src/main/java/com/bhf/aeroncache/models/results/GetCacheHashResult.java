package com.bhf.aeroncache.models.results;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * The result of a get-hash request: the content hash of a cache (or counter cache), recomputed by the
 * cluster if it was stale.
 *
 * @param <I> the cache id type.
 */
@Getter
@Setter
@RequiredArgsConstructor
@Flyweight
public class GetCacheHashResult<I extends Reusable> implements Reusable<GetCacheHashResult<I>> {

    final I cacheId;

    final RequestId requestId = new RequestId();
    CacheOperationStatus status = CacheOperationStatus.NONE;
    long hash = 0L;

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
        cacheId.clear();
        requestId.clear();
        status = CacheOperationStatus.NONE;
        hash = 0L;
    }

    public void clearReusableFields() {
        requestId.clear();
        status = CacheOperationStatus.NONE;
        hash = 0L;
    }

    @Override
    public void copyFrom(GetCacheHashResult<I> source) {
        this.cacheId.copyFrom(source.cacheId);
        this.requestId.copyFrom(source.requestId);
        this.status = source.status;
        this.hash = source.hash;
    }

    @Override
    public void copyFrom(Reusable<GetCacheHashResult<I>> source) {
        this.copyFrom(source.value());
    }

    @Override
    public GetCacheHashResult<I> value() {
        return this;
    }
}
