package com.bhf.aeroncache.models.results;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * The result of a request to remove a cache entry.
 *
 * @param <I> The type of the cache ID.
 * @param <K> The type of the key for the entry that has been removed.
 */
@Getter
@Setter
@RequiredArgsConstructor
@Flyweight
public class RemoveCacheEntryResult<I extends Reusable, K extends Reusable> implements Reusable<RemoveCacheEntryResult<I, K>> {

    final I cacheId;
    final K key;
    boolean removed = false;
    final RequestId requestId = new RequestId();
    CacheOperationStatus status = CacheOperationStatus.NONE;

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

    /**
     * {@inheritDoc}
     */
    @Override
    public void clear() {
        key.clear();
        cacheId.clear();
        requestId.clear();
        removed = false;
        status = CacheOperationStatus.NONE;
    }

    public void clearReusableFields() {
        key.clear();
        requestId.clear();
        removed = false;
        status = CacheOperationStatus.NONE;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void copyFrom(RemoveCacheEntryResult<I, K> source) {
        this.key.copyFrom(source.key);
        this.cacheId.copyFrom(source.cacheId);
        this.requestId.copyFrom(source.requestId);
        this.removed = source.removed;
        this.status = source.status;
    }

    @Override
    public void copyFrom(Reusable<RemoveCacheEntryResult<I, K>> source) {
        this.copyFrom(source.value());
    }

    @Override
    public RemoveCacheEntryResult<I, K> value() {
        return this;
    }
}
