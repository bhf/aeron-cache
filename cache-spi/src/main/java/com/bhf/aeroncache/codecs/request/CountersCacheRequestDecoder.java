package com.bhf.aeroncache.codecs.request;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.requests.IncrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.DecrementCounterRequestDetails;
import com.bhf.aeroncache.models.requests.SetCounterRequestDetails;
import org.agrona.DirectBuffer;

public interface CountersCacheRequestDecoder<I extends Reusable, K extends Reusable, V extends Reusable> extends CacheRequestDecoder<I,K, ReusableLong>{

    void decodeIncrementCounterRequest(DirectBuffer buffer, int offset, IncrementCounterRequestDetails<I, K> incrementCounterRequestDetails);
    void decodeDecrementCounterRequest(DirectBuffer buffer, int offset, DecrementCounterRequestDetails<I, K> decrementCounterRequestDetails);
    void decodeSetCounterRequest(DirectBuffer buffer, int offset, SetCounterRequestDetails<I, K> setCounterRequestDetails);

    /**
     * Allocation-free variants of the counter decodes that wrap the request's requestId var-data onto
     * {@code requestIdView} (zero-copy) instead of materializing it as a String, so the requestId can be
     * echoed straight back into the response. Used by the direct counter paths.
     */
    default void decodeIncrementCounterRequest(DirectBuffer buffer, int offset, IncrementCounterRequestDetails<I, K> incrementCounterRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight increment decode is not supported for this cache type");
    }

    default void decodeDecrementCounterRequest(DirectBuffer buffer, int offset, DecrementCounterRequestDetails<I, K> decrementCounterRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight decrement decode is not supported for this cache type");
    }

    default void decodeSetCounterRequest(DirectBuffer buffer, int offset, SetCounterRequestDetails<I, K> setCounterRequestDetails, DirectBuffer requestIdView) {
        throw new UnsupportedOperationException("Flyweight set-counter decode is not supported for this cache type");
    }
}
