package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheEntrySnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheIdSnapshotCodec;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@DisplayName("MapCacheFactory")
class MapCacheFactoryTest {

    @Test
    @DisplayName("returns a PooledMapCache by default (TEMPORARY: pooling defaulted on for CI)")
    void returnsPooledMapCacheByDefault() {
        // Arrange: TEMPORARY - pooling is defaulted on unless AERON_CACHE_POOLING_ENABLED is set to a
        // falsey value. Revert this (and MapCacheFactory#isPoolingEnabled) to assert MapCache by default
        // before shipping.
        var factory = new MapCacheFactory<ReusableString, ReusableString, ReusableString>();

        // Act
        var cache = factory.getNewCache(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier,
                SupplierUtils.stringSupplier, SupplierUtils.mapSupplier,
                new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>()),
                new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>()));

        // Assert
        assertInstanceOf(com.bhf.aeroncache.services.cache.pooled.PooledMapCache.class, cache);
    }
}
