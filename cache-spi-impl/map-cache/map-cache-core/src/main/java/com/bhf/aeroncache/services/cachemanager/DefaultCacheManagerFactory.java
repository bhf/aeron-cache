package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.codecs.CacheTimersCodec;
import com.bhf.aeroncache.codecs.ReusableBytesTimersCodec;
import com.bhf.aeroncache.codecs.ReusableStringTimersCodec;
import com.bhf.aeroncache.codecs.request.CacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.CountersCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableBytesCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableBytesCountersCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCacheRequestDecoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCountersCacheRequestDecoder;
import com.bhf.aeroncache.codecs.response.CacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.CountersCacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.ReusableBytesCacheResponseEncoder;
import com.bhf.aeroncache.codecs.response.ReusableBytesCountersCacheResponseEncoder;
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

/**
 * Wires the default cache manager stack.
 *
 * <p>The in-memory representation of cache keys and values is selectable: the default is the
 * String-backed {@code ReusableString} stack; set the {@value #VALUE_REPR_PROPERTY} system property (or
 * the {@value #VALUE_REPR_ENV_VAR} environment variable) to {@code bytes} to use the buffer-backed
 * {@code ReusableBytes} stack instead. The SBE wire format is identical either way; only the internal
 * representation and the backend decode/encode path change.</p>
 */
public class DefaultCacheManagerFactory extends MapCacheManagerFactory<Reusable<?>, Reusable<?>, Reusable<?>> {

    /** System property selecting the representation: {@code string} (default) or {@code bytes}. */
    public static final String VALUE_REPR_PROPERTY = "aeron.cache.value.repr";
    /** Environment variable selecting the representation; consulted if the system property is unset. */
    public static final String VALUE_REPR_ENV_VAR = "AERON_CACHE_VALUE_REPR";
    private static final String BYTES_REPR = "bytes";

    private static final StreamingHasher<String> cacheIdSnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final StreamingHasher<String> cacheEntrySnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final StreamingHasher<String> countersCacheEntrySnapshotCodecHasher = new NoOpStreamingHasher<>();
    private static final MultiTypeStreamingHasher<String, Long> multiTypeStreamingHasher = new NoOpMultiTypeStreamingHasher<>();

    public DefaultCacheManagerFactory() {
        this(isBytesRepr());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private DefaultCacheManagerFactory(boolean bytes) {
        super((Supplier) (bytes ? SupplierUtils.bytesSupplier : SupplierUtils.stringSupplier),
                (Supplier) (bytes ? SupplierUtils.bytesSupplier : SupplierUtils.stringSupplier),
                (Supplier) (bytes ? SupplierUtils.bytesSupplier : SupplierUtils.stringSupplier),
                (Supplier) (bytes ? SupplierUtils.bytesMapSupplier : SupplierUtils.mapSupplier),
                (CacheIdSnapshotCodec) (bytes
                        ? new ReusableBytesCacheIdSnapshotCodec(cacheIdSnapshotCodecHasher)
                        : new ReusableStringCacheIdSnapshotCodec(cacheIdSnapshotCodecHasher)),
                (CacheEntrySnapshotCodec) (bytes
                        ? new ReusableBytesCacheEntrySnapshotCodec(cacheEntrySnapshotCodecHasher)
                        : new ReusableStringCacheEntrySnapshotCodec(cacheEntrySnapshotCodecHasher)),
                (CacheEntrySnapshotCodec) (bytes
                        ? new ReusableBytesCountersCacheEntrySnapshotCodec(countersCacheEntrySnapshotCodecHasher)
                        : new CountersCacheEntrySnapshotCodec(countersCacheEntrySnapshotCodecHasher)),
                (CacheResponseEncoder) (bytes
                        ? new ReusableBytesCacheResponseEncoder()
                        : new ReusableStringCacheResponseEncoder()),
                (CacheRequestDecoder) (bytes
                        ? new ReusableBytesCacheRequestDecoder()
                        : new ReusableStringCacheRequestDecoder()),
                (CacheTimersCodec) (bytes
                        ? new ReusableBytesTimersCodec(multiTypeStreamingHasher)
                        : new ReusableStringTimersCodec(multiTypeStreamingHasher)),
                (CountersCacheResponseEncoder) (bytes
                        ? new ReusableBytesCountersCacheResponseEncoder()
                        : new ReusableStringCountersCacheResponseEncoder()),
                (CountersCacheRequestDecoder) (bytes
                        ? new ReusableBytesCountersCacheRequestDecoder()
                        : new ReusableStringCountersCacheRequestDecoder()));
    }

    /**
     * @return {@code true} if the buffer-backed representation is selected via the system property or
     *         environment variable, else {@code false} (the default String representation).
     */
    public static boolean isBytesRepr() {
        String fromProperty = System.getProperty(VALUE_REPR_PROPERTY);
        String selected = fromProperty != null ? fromProperty : System.getenv(VALUE_REPR_ENV_VAR);
        return selected != null && BYTES_REPR.equalsIgnoreCase(selected.trim());
    }
}
