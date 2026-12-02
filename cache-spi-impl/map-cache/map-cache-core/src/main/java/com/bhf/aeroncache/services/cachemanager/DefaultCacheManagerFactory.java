package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.codecs.CacheTimersCodec;
import com.bhf.aeroncache.codecs.ReusableStringTimersCodec;
import com.bhf.aeroncache.codecs.request.CacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.CountersCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCountersCacheRequestDecoder;
import com.bhf.aeroncache.codecs.response.CacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.CountersCacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCountersCacheResponseEncoder;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.services.cache.snapshot.*;
import com.bhf.aeroncache.services.integrity.MultiTypeStreamingHasher;
import com.bhf.aeroncache.services.integrity.NoOpMultiTypeStreamingHasher;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.utils.SupplierUtils;

import java.util.function.Supplier;

public class DefaultCacheManagerFactory extends MapCacheManagerFactory<Reusable<?>, Reusable<?>, Reusable<?>> {

    private static final StreamingHasher<String> cacheIdSnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final StreamingHasher<String> cacheEntrySnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final StreamingHasher<String> countersCacheEntrySnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final MultiTypeStreamingHasher<String, Long> multiTypeStreamingHasher = new NoOpMultiTypeStreamingHasher<>();

    public DefaultCacheManagerFactory() {
        super((Supplier) SupplierUtils.stringSupplier,
                (Supplier) SupplierUtils.stringSupplier,
                (Supplier) SupplierUtils.stringSupplier,
                (Supplier) SupplierUtils.mapSupplier,
                (CacheIdSnapshotCodec) new ReusableStringCacheIdSnapshotCodec(cacheIdSnapshotCodecHasher),
                (CacheEntrySnapshotCodec) new ReusableStringCacheEntrySnapshotCodec(cacheEntrySnapshotCodecHasher),
                (CacheEntrySnapshotCodec) new CountersCacheEntrySnapshotCodec(countersCacheEntrySnapshotCodecHasher),
                (CacheResponseEncoder) new ReusableStringCacheResponseEncoder(),
                (CacheRequestDecoder) new ReusableStringCacheRequestDecoder(),
                (CacheTimersCodec) new ReusableStringTimersCodec(multiTypeStreamingHasher),
                (CountersCacheResponseEncoder) new ReusableStringCountersCacheResponseEncoder(),
                (CountersCacheRequestDecoder) new ReusableStringCountersCacheRequestDecoder());
    }
}
