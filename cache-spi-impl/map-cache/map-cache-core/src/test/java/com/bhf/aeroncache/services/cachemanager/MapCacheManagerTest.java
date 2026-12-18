package com.bhf.aeroncache.services.cachemanager;

import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheEntrySnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheIdSnapshotCodec;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("MapCacheManager")
class MapCacheManagerTest {

    private static final String CACHE_ID = "orders";
    private static final String KEY = "k1";
    private static final String VALUE = "v1";

    private MapCacheManager<ReusableString, ReusableString, ReusableString> manager;

    @BeforeEach
    void setUp() {
        manager = new MapCacheManager<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier,
                SupplierUtils.stringSupplier, SupplierUtils.mapSupplier,
                new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>()),
                new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>()));
    }

    private void addEntry(String cacheId, String key, String value) {
        manager.getCache(ReusableString.build(cacheId)).add(ReusableString.build(key), ReusableString.build(value));
    }

    @Test
    @DisplayName("creating a new cache succeeds and the cache becomes retrievable")
    void createCacheSucceeds() {
        var result = manager.createCache(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(CACHE_ID, result.getCacheId().value());
        assertNotNull(manager.getCache(ReusableString.build(CACHE_ID)));
    }

    @Test
    @DisplayName("creating a cache that already exists reports CACHE_EXISTS")
    void createDuplicateCacheReportsExists() {
        manager.createCache(ReusableString.build(CACHE_ID));

        var result = manager.createCache(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.CACHE_EXISTS, result.getStatus());
    }

    @Test
    @DisplayName("getCache returns null for an unknown cache")
    void getUnknownCacheReturnsNull() {
        assertNull(manager.getCache(ReusableString.build("missing")));
    }

    @Test
    @DisplayName("getCacheEntry returns the stored value for an existing cache and key")
    void getCacheEntryReturnsValue() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, KEY, VALUE);

        var result = manager.getCacheEntry(ReusableString.build(CACHE_ID), ReusableString.build(KEY));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(KEY, result.getEntryKey().value());
        assertEquals(VALUE, result.getEntryValue().value());
    }

    @Test
    @DisplayName("getCacheEntry on an unknown cache reports UNKNOWN_CACHE")
    void getCacheEntryUnknownCache() {
        var result = manager.getCacheEntry(ReusableString.build("missing"), ReusableString.build(KEY));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("getAllCacheEntries returns every entry for an existing cache")
    void getAllCacheEntriesReturnsEntries() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, "k1", "v1");
        addEntry(CACHE_ID, "k2", "v2");

        var result = manager.getAllCacheEntries(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(2, result.getValues().size());
    }

    @Test
    @DisplayName("getAllCacheEntries on an unknown cache reports UNKNOWN_CACHE")
    void getAllCacheEntriesUnknownCache() {
        var result = manager.getAllCacheEntries(ReusableString.build("missing"));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("getCacheHash returns the cache's content hash for an existing cache")
    void getCacheHashReturnsContentHash() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, "k1", "v1");
        addEntry(CACHE_ID, "k2", "v2");

        var result = manager.getCacheHash(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(CACHE_ID, result.getCacheId().value());
        assertEquals(manager.getCache(ReusableString.build(CACHE_ID)).getContentHash(), result.getHash());
    }

    @Test
    @DisplayName("getCacheHash on an unknown cache reports UNKNOWN_CACHE")
    void getCacheHashUnknownCache() {
        var result = manager.getCacheHash(ReusableString.build("missing"));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("removeCacheEntry removes an existing entry")
    void removeCacheEntrySucceeds() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, KEY, VALUE);

        var result = manager.removeCacheEntry(ReusableString.build(CACHE_ID), ReusableString.build(KEY));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(0, manager.getAllCacheEntries(ReusableString.build(CACHE_ID)).getValues().size());
    }

    @Test
    @DisplayName("removeCacheEntry on an unknown cache reports UNKNOWN_CACHE")
    void removeCacheEntryUnknownCache() {
        var result = manager.removeCacheEntry(ReusableString.build("missing"), ReusableString.build(KEY));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("clearCache empties an existing cache")
    void clearCacheSucceeds() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, "k1", "v1");
        addEntry(CACHE_ID, "k2", "v2");

        var result = manager.clearCache(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(0, manager.getAllCacheEntries(ReusableString.build(CACHE_ID)).getValues().size());
    }

    @Test
    @DisplayName("clearCache on an unknown cache reports UNKNOWN_CACHE")
    void clearCacheUnknownCache() {
        var result = manager.clearCache(ReusableString.build("missing"));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("deleteCache removes the cache so it can no longer be retrieved")
    void deleteCacheSucceeds() {
        manager.createCache(ReusableString.build(CACHE_ID));

        var result = manager.deleteCache(ReusableString.build(CACHE_ID));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertNull(manager.getCache(ReusableString.build(CACHE_ID)));
    }

    @Test
    @DisplayName("deleteCache on an unknown cache reports UNKNOWN_CACHE")
    void deleteCacheUnknownCache() {
        var result = manager.deleteCache(ReusableString.build("missing"));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("patchValue merge-patches an existing JSON entry")
    void patchValueSucceeds() {
        manager.createCache(ReusableString.build(CACHE_ID));
        addEntry(CACHE_ID, KEY, "{\"a\":1}");

        var result = manager.patchValue(ReusableString.build(CACHE_ID), ReusableString.build(KEY), ReusableString.build("{\"b\":2}"));

        assertEquals(CacheOperationStatus.SUCCESS, result.getStatus());
        assertEquals(KEY, result.getEntryKey().value());
        var patched = result.getEntryValue().value();
        assertTrue(patched.contains("\"a\":1"), patched);
        assertTrue(patched.contains("\"b\":2"), patched);
    }

    @Test
    @DisplayName("patchValue on an unknown cache reports UNKNOWN_CACHE")
    void patchValueUnknownCache() {
        var result = manager.patchValue(ReusableString.build("missing"), ReusableString.build(KEY), ReusableString.build("{\"b\":2}"));

        assertEquals(CacheOperationStatus.UNKNOWN_CACHE, result.getStatus());
    }

    @Test
    @DisplayName("getCacheStatsResult returns one stats entry per cache")
    void getCacheStatsResultReturnsPerCacheStats() {
        manager.createCache(ReusableString.build("cache-a"));
        manager.createCache(ReusableString.build("cache-b"));
        addEntry("cache-a", KEY, VALUE);

        var result = manager.getCacheStatsResult();

        assertEquals(2, result.getStats().size());
    }
}
