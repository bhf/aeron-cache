package com.bhf.aeroncache.models.results;

import com.bhf.aeroncache.annotations.Flyweight;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import lombok.Getter;
import lombok.Setter;

/**
 * The result of a request to make an addition to a cache.
 *
 * @param <I> The type of the cache ID.
 * @param <K> The type of the key used in the cache.
 */
@Getter
@Setter
@Flyweight
public class AddCacheEntryResult<I extends Reusable, K extends Reusable> implements Reusable<AddCacheEntryResult<I, K>> {

    final I cacheId;
    boolean entryAdded;
    final K entryKey;
    final RequestId requestId = new RequestId();
    CacheOperationStatus status = CacheOperationStatus.NONE;

    public AddCacheEntryResult(I cacheID, K entryKey) {
        this.cacheId = cacheID;
        this.entryKey = entryKey;
    }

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
        entryAdded = false;
        entryKey.clear();
        cacheId.clear();
        requestId.clear();
        status = CacheOperationStatus.NONE;
    }

    public void clearReusableFields() {
        entryAdded = false;
        entryKey.clear();
        requestId.clear();
        status = CacheOperationStatus.NONE;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void copyFrom(AddCacheEntryResult<I, K> source) {
        this.entryAdded = source.entryAdded;
        this.entryKey.copyFrom(source.entryKey);
        this.cacheId.copyFrom(source.cacheId);
        this.requestId.copyFrom(source.requestId);
        this.status = source.status;
    }

    @Override
    public void copyFrom(Reusable<AddCacheEntryResult<I, K>> source) {
        this.copyFrom(source.value());
    }

    @Override
    public AddCacheEntryResult<I, K> value() {
        return this;
    }
}
