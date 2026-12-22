package com.bhf.aeroncache.services.cacheclient;

import com.bhf.aeroncache.codecs.request.CacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.CountersCacheRequestEncoder;
import com.bhf.aeroncache.codecs.response.CacheResponseDecoder;
import com.bhf.aeroncache.codecs.response.CountersCacheResponseDecoder;
import com.bhf.aeroncache.models.Reusable;

import java.util.function.Supplier;

/**
 * A factory for creating things which an AeronCache Client needs given a particular
 * implementation of a cache-spi.
 */
public interface CacheClientFactory<I extends Reusable, K extends Reusable, V extends Reusable> {

    CacheRequestEncoder<I,K,V> getCacheRequestEncoder();

    CacheResponseDecoder<I,K,V> getCacheResponseDecoder();

    CacheClientSchemDetailsProvider getSchemaDetails();

    Supplier<I> getIndexSupplier();

    Supplier<K> getKeySupplier();

    Supplier<V> getValueSupplier();

    CountersCacheRequestEncoder<I,K,V> getCountersRequestEncoder();

    CountersCacheResponseDecoder<I,K,V> getCountersResponseDecoder();

    /**
     * A response decoder that decodes into buffer-backed (ReusableBytes) result fields, for callers that want
     * zero-copy decode of the cluster var-data instead of materialising Strings. Optional: a factory that does not
     * supply one throws. Returned raw because its result types differ from this factory's declared {@code I,K,V}.
     */
    @SuppressWarnings("rawtypes")
    default CacheResponseDecoder getBytesCacheResponseDecoder() {
        throw new UnsupportedOperationException("Bytes-backed cache response decoder not provided by this factory");
    }

    /**
     * The counters counterpart of {@link #getBytesCacheResponseDecoder()}: decodes counter responses into
     * buffer-backed (ReusableBytes) id/key fields, with counter values left as fixed-length longs. Optional.
     */
    @SuppressWarnings("rawtypes")
    default CountersCacheResponseDecoder getBytesCountersResponseDecoder() {
        throw new UnsupportedOperationException("Bytes-backed counters response decoder not provided by this factory");
    }
}
