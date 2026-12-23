package com.bhf.aeroncache.codecs.request;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

public interface CountersCacheRequestEncoder<I, K, V> extends CacheRequestEncoder<I,K,V>{

    int encodeIncrementCounterRequest(String requestId, I cacheId, K counterId, long amount, long ttl, MutableDirectBuffer msgBuffer);
    int encodeDecrementCounterRequest(String requestId, I cacheId, K counterId, long amount, long ttl, MutableDirectBuffer msgBuffer);
    int encodeSetCounterRequest(String requestId, I cacheId, K counterId, long counterValue, long ttl, MutableDirectBuffer msgBuffer);

    /*
     * Zero-copy overloads for the counter value ops. The counter value is a fixed int64 field (not var-data), so
     * only cacheId/counterId travel as length-bounded DirectBuffer views; see the notes on {@link CacheRequestEncoder}.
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

    /*
     * Full zero-copy overloads: the requestId (correlationId) also travels as a length-bounded DirectBuffer view,
     * written with putRequestId in var-data call order; see the notes on {@link CacheRequestEncoder}.
     */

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
