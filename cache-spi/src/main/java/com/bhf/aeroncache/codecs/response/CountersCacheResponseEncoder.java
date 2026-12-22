package com.bhf.aeroncache.codecs.response;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.DecrementCounterResult;
import com.bhf.aeroncache.models.results.IncrementCounterResult;
import com.bhf.aeroncache.models.results.SetCounterResult;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

public interface CountersCacheResponseEncoder<I extends Reusable, K extends Reusable, V extends Reusable> extends CacheResponseEncoder<I,K,V>{
    int encodeIncrementResult(I cacheId, IncrementCounterResult<I, K> result, MutableDirectBuffer egressBuffer);
    int encodeDecrementResult(I cacheId, DecrementCounterResult<I, K> result, MutableDirectBuffer egressBuffer);
    int encodeSetCounterResult(I cacheId, SetCounterResult<I, K> result, MutableDirectBuffer egressBuffer);

    /**
     * Allocation-free variants that write the echoed requestId straight from {@code requestIdView} via
     * {@code putRequestId}, rather than reading a String off the result. Used by the direct counter paths.
     */
    default int encodeIncrementResult(I cacheId, IncrementCounterResult<I, K> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight increment encode is not supported for this cache type");
    }

    default int encodeDecrementResult(I cacheId, DecrementCounterResult<I, K> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight decrement encode is not supported for this cache type");
    }

    default int encodeSetCounterResult(I cacheId, SetCounterResult<I, K> result, DirectBuffer requestIdView, MutableDirectBuffer egressBuffer) {
        throw new UnsupportedOperationException("Flyweight set-counter encode is not supported for this cache type");
    }
}
