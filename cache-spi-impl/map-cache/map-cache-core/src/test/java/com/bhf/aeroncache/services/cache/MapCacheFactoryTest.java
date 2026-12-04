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
    @DisplayName("returns a plain MapCache when pooling is not enabled (the default)")
    void returnsMapCacheByDefault() {
        // Arrange: pooling is off unless AERON_CACHE_POOLING_ENABLED=true in the environment.
        var factory = new MapCacheFactory<ReusableString, ReusableString, ReusableString>();

        // Act
        var cache = factory.getNewCache(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier,
                SupplierUtils.stringSupplier, SupplierUtils.mapSupplier,
                new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>()),
                new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>()));

        // Assert
        assertInstanceOf(MapCache.class, cache);
    }
}
