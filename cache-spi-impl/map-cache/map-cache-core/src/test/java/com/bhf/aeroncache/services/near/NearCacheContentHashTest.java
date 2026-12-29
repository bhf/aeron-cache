package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.TestFnvStreamingHasher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** With a hasher that hashes: near caches must agree with each other and with a hash of the plain entries. */
class NearCacheContentHashTest {

    private static final Map<String, Object> ENTRIES = Map.of("b", "two", "a", "one", "clé", "é", "\ue000", "x", "😀", "y");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should hash its contents however they are held")
    void shouldHashContents(boolean concurrent) {
        long expected = ContentHashes.hashOf(ENTRIES, new TestFnvStreamingHasher());

        for (NearCache<String, Object> sut : new NearCache[]{
                new NearCacheInstance<String, Object>("cache", concurrent), new BytesKeyedNearCacheInstance<>(concurrent)}) {
            ENTRIES.forEach(sut::put);
            assertEquals(expected, sut.contentHash(new TestFnvStreamingHasher()));

            sut.put("a", "changed");
            assertNotEquals(expected, sut.contentHash(new TestFnvStreamingHasher()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Should keep counters apart when they are rewritten")
    void shouldRewriteCounters(boolean concurrent) {
        var sut = new BytesKeyedNearCacheInstance<Object>(concurrent);
        var expected = new HashMap<String, Object>();

        for (long i = 0; i < 500; i++) {
            sut.put("counter" + i % 37, i);
            expected.put("counter" + i % 37, i);
            if (i % 11 == 0) {
                sut.remove("counter" + i % 7);
                expected.remove("counter" + i % 7);
            }
        }

        assertEquals(expected, new HashMap<>(sut.snapshot()));
        expected.forEach((key, value) -> assertEquals(value, sut.get(key)));
    }
}
