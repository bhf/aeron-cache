package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.services.cache.AbstractCache;
import com.bhf.aeroncache.services.cache.snapshot.CountersCacheEntrySnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheIdSnapshotCodec;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.agrona.collections.Object2ObjectHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("MapCountersCacheManager")
class MapCountersCacheManagerTest {

    private static final String CACHE_ID = "counters";
    private static final String KEY = "c1";

    private MapCountersCacheManager<ReusableString, ReusableString> manager;

    @BeforeEach
    void setUp() {
        Supplier<Map<ReusableString, ReusableLong>> countersMapSupplier = Object2ObjectHashMap::new;
        manager = new MapCountersCacheManager<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier,
                SupplierUtils.longSupplier, countersMapSupplier,
                new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>()),
                new CountersCacheEntrySnapshotCodec(new NoOpStreamingHasher<>()));
    }

    private void createCacheWithCounter(String cacheId, String key, long initial) {
        manager.createCache(ReusableString.build(cacheId));
        var counter = new ReusableLong();
        counter.copyFrom(initial);
        manager.getCache(ReusableString.build(cacheId)).add(ReusableString.build(key), counter);
    }

    @Test
    @DisplayName("incrementCounter adds to an existing counter and returns the new value")
    void incrementSucceeds() {
        createCacheWithCounter(CACHE_ID, KEY, 10L);

        var result = manager.incrementCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 5L);

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(15L, result.getCounterValue());
        assertEquals(CACHE_ID, result.getCacheId().value());
        assertEquals(KEY, result.getKey().value());
    }

    @Test
    @DisplayName("incrementCounter on a missing counter reports UNKNOWN_KEY")
    void incrementUnknownKey() {
        manager.createCache(ReusableString.build(CACHE_ID));

        var result = manager.incrementCounter(ReusableString.build(CACHE_ID), ReusableString.build("missing"), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_KEY, result.getStatus());
    }

    @Test
    @DisplayName("incrementCounter on a missing cache reports UNKNOWN_CACHE")
    void incrementUnknownCache() {
        var result = manager.incrementCounter(ReusableString.build("missing"), ReusableString.build(KEY), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("decrementCounter subtracts from an existing counter and returns the new value")
    void decrementSucceeds() {
        createCacheWithCounter(CACHE_ID, KEY, 10L);

        var result = manager.decrementCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 4L);

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(6L, result.getCounterValue());
    }

    @Test
    @DisplayName("decrementCounter on a missing counter reports UNKNOWN_KEY")
    void decrementUnknownKey() {
        manager.createCache(ReusableString.build(CACHE_ID));

        var result = manager.decrementCounter(ReusableString.build(CACHE_ID), ReusableString.build("missing"), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_KEY, result.getStatus());
    }

    @Test
    @DisplayName("decrementCounter on a missing cache reports UNKNOWN_CACHE")
    void decrementUnknownCache() {
        var result = manager.decrementCounter(ReusableString.build("missing"), ReusableString.build(KEY), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("setCounter overwrites an existing counter with the given value")
    void setSucceeds() {
        createCacheWithCounter(CACHE_ID, KEY, 10L);

        var result = manager.setCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 99L);

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(99L, result.getCounterValue());
    }

    @Test
    @DisplayName("setCounter on a missing counter reports UNKNOWN_KEY")
    void setUnknownKey() {
        manager.createCache(ReusableString.build(CACHE_ID));

        var result = manager.setCounter(ReusableString.build(CACHE_ID), ReusableString.build("missing"), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_KEY, result.getStatus());
    }

    @Test
    @DisplayName("setCounter on a missing cache reports UNKNOWN_CACHE")
    void setUnknownCache() {
        var result = manager.setCounter(ReusableString.build("missing"), ReusableString.build(KEY), 1L);

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("in-place counter mutations bump the cache's mutation version so a cached hash is invalidated")
    void inPlaceMutationsBumpVersion() {
        // Arrange: counter mutations change the stored value in place, bypassing MapCache's own mutators,
        // so the manager must bump the version itself.
        createCacheWithCounter(CACHE_ID, KEY, 10L);
        long afterCreate = mutationVersion();

        // Act + Assert
        manager.incrementCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 1L);
        long afterIncrement = mutationVersion();
        assertTrue(afterIncrement > afterCreate, "increment must bump the version");

        manager.decrementCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 1L);
        long afterDecrement = mutationVersion();
        assertTrue(afterDecrement > afterIncrement, "decrement must bump the version");

        manager.setCounter(ReusableString.build(CACHE_ID), ReusableString.build(KEY), 99L);
        long afterSet = mutationVersion();
        assertTrue(afterSet > afterDecrement, "set must bump the version");
    }

    @Test
    @DisplayName("a failed (unknown key) counter mutation does not bump the version")
    void failedMutationDoesNotBumpVersion() {
        // Arrange
        createCacheWithCounter(CACHE_ID, KEY, 10L);
        long before = mutationVersion();

        // Act
        manager.incrementCounter(ReusableString.build(CACHE_ID), ReusableString.build("missing"), 1L);

        // Assert
        assertEquals(before, mutationVersion());
    }

    private long mutationVersion() {
        return ((AbstractCache<?, ?, ?>) manager.getCache(ReusableString.build(CACHE_ID))).getMutationVersion();
    }
}
