package com.bhf.aeroncache.codecs.request;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

public interface CountersCacheRequestEncoder<I, K, V> extends CacheRequestEncoder<I,K,V>{

    int encodeIncrementCounterRequest(String requestId, I cacheId, K counterId, long amount, long ttl, MutableDirectBuffer msgBuffer);
    int encodeDecrementCounterRequest(String requestId, I cacheId, K counterId, long amount, long ttl, MutableDirectBuffer msgBuffer);
    int encodeSetCounterRequest(String requestId, I cacheId, K counterId, long counterValue, long ttl, MutableDirectBuffer msgBuffer);

    /*
     * Zero-copy overloads; the counter value is a fixed int64 (not var-data), so only cacheId/counterId are views.
     * See {@link CacheRequestEncoder}.
     */

    default int encodeAddCounterEntry(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy addCounterEntry not supported by this encoder");
    }

    default int encodeIncrementCounterRequest(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy incrementCounter not supported by this encoder");
    }

    default int encodeDecrementCounterRequest(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy decrementCounter not supported by this encoder");
    }

    default int encodeSetCounterRequest(String requestId, DirectBuffer cacheId, DirectBuffer counterId, long counterValue, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy setCounter not supported by this encoder");
    }

    /* Full zero-copy overloads: requestId also travels as a view. See {@link CacheRequestEncoder}. */

    default int encodeAddCounterEntry(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long initialValue, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId addCounterEntry not supported by this encoder");
    }

    default int encodeIncrementCounterRequest(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId incrementCounter not supported by this encoder");
    }

    default int encodeDecrementCounterRequest(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long amount, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId decrementCounter not supported by this encoder");
    }

    default int encodeSetCounterRequest(DirectBuffer requestId, DirectBuffer cacheId, DirectBuffer counterId, long counterValue, long ttl, MutableDirectBuffer msgBuffer) {
        throw new UnsupportedOperationException("Zero-copy requestId setCounter not supported by this encoder");
    }
}
