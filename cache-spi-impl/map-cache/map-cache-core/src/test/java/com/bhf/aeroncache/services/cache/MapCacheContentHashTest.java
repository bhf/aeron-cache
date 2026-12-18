package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheEntrySnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.ReusableStringCacheIdSnapshotCodec;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.TestFnvStreamingHasher;
import com.bhf.aeroncache.services.patch.JSONPatchProvider;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@DisplayName("MapCache content hash")
class MapCacheContentHashTest {

    private TestFnvStreamingHasher hasher;

    private MapCache<ReusableString, ReusableString, ReusableString> newCache() {
        return new MapCache<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier,
                SupplierUtils.stringSupplier, SupplierUtils.mapSupplier,
                new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>()),
                new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>()), new JSONPatchProvider<>(),
                hasher);
    }

    private void put(MapCache<ReusableString, ReusableString, ReusableString> cache, String key, String value) {
        cache.add(ReusableString.build(key), ReusableString.build(value));
    }

    @Test
    @DisplayName("is independent of entry insertion order")
    void independentOfInsertionOrder() {
        // Arrange
        hasher = new TestFnvStreamingHasher();
        var a = newCache();
        put(a, "k1", "v1");
        put(a, "k2", "v2");
        put(a, "k3", "v3");

        hasher = new TestFnvStreamingHasher();
        var b = newCache();
        put(b, "k3", "v3");
        put(b, "k1", "v1");
        put(b, "k2", "v2");

        // Act: each cache hashes with its own injected hasher, both seeded identically
        long hashA = a.getContentHash();
        long hashB = b.getContentHash();

        // Assert
        assertEquals(hashA, hashB);
    }

    @Test
    @DisplayName("changes when an entry is added, patched, removed or the cache is cleared")
    void changesOnEveryMutation() {
        // Arrange
        hasher = new TestFnvStreamingHasher();
        var cache = newCache();
        put(cache, "k1", "{\"a\":1}");
        long afterAdd = cache.getContentHash();

        // Act + Assert: patch
        cache.patchValue(ReusableString.build("k1"), ReusableString.build("{\"a\":2}"));
        long afterPatch = cache.getContentHash();
        assertNotEquals(afterAdd, afterPatch);

        // Act + Assert: add another
        put(cache, "k2", "{\"b\":1}");
        long afterSecondAdd = cache.getContentHash();
        assertNotEquals(afterPatch, afterSecondAdd);

        // Act + Assert: remove
        cache.remove(ReusableString.build("k2"));
        long afterRemove = cache.getContentHash();
        assertNotEquals(afterSecondAdd, afterRemove);

        // Act + Assert: clear
        cache.clearEntries();
        long afterClear = cache.getContentHash();
        assertNotEquals(afterRemove, afterClear);
    }

    @Test
    @DisplayName("is cached between reads and only recomputed after a mutation")
    void cachedUntilMutated() {
        // Arrange
        hasher = new TestFnvStreamingHasher();
        var cache = newCache();
        put(cache, "k1", "v1");

        // Act: first read computes, second read reuses the cached value
        cache.getContentHash();
        int resetsAfterFirstRead = hasher.getResets();
        cache.getContentHash();
        int resetsAfterSecondRead = hasher.getResets();

        // a mutation then a read must recompute
        put(cache, "k2", "v2");
        cache.getContentHash();
        int resetsAfterMutationRead = hasher.getResets();

        // Assert
        assertEquals(resetsAfterFirstRead, resetsAfterSecondRead, "unchanged cache must not be re-hashed");
        assertEquals(resetsAfterFirstRead + 1, resetsAfterMutationRead, "a mutated cache must be re-hashed once");
    }

    @Test
    @DisplayName("matches a hash computed over the same entries the near-cache way")
    void matchesNearCacheHash() {
        // Arrange
        hasher = new TestFnvStreamingHasher();
        var cache = newCache();
        put(cache, "k1", "v1");
        put(cache, "k2", "v2");
        put(cache, "k3", "v3");

        Map<String, String> sameEntries = new LinkedHashMap<>();
        sameEntries.put("k2", "v2");
        sameEntries.put("k3", "v3");
        sameEntries.put("k1", "v1");

        // Act
        long clusterHash = cache.getContentHash();
        long nearHash = ContentHashes.hashOf(sameEntries, new TestFnvStreamingHasher());

        // Assert
        assertEquals(clusterHash, nearHash);
    }
}
