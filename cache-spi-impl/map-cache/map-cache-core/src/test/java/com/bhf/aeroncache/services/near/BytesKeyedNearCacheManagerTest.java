package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.events.CacheUpdateEvent.EventType;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("BytesKeyedNearCacheManager")
class BytesKeyedNearCacheManagerTest {

    private static final String CACHE_ID = "cacheA";
    private static final String KEY = "k1";

    private static DirectBuffer view(String s) {
        return new UnsafeBuffer(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(Object value) {
        return ((ReusableBytes) value).asString();
    }

    @Test
    @DisplayName("serves a warm point read from a byte-view without a String key")
    void servesPointReadFromView() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.put(CACHE_ID, KEY, "{\"a\":1}");

        // Act
        var value = manager.getPointRead(view(CACHE_ID), view(KEY));

        // Assert
        assertEquals("{\"a\":1}", text(value));
    }

    @Test
    @DisplayName("reports a miss for an absent key and for a cache that is not warm")
    void reportsMisses() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.put(CACHE_ID, KEY, "{\"a\":1}");

        // Act
        var absentKey = manager.getPointRead(view(CACHE_ID), view("other"));
        var absentCache = manager.getPointRead(view("missingCache"), view(KEY));

        // Assert
        assertSame(NearCacheManager.NEAR_CACHE_MISS, absentKey);
        assertSame(NearCacheManager.NEAR_CACHE_MISS, absentCache);
    }

    @Test
    @DisplayName("reflects the latest value when an existing key is rewritten in place")
    void rewritesExistingKeyInPlace() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.handleCacheUpdate(CACHE_ID, EventType.ADD_ITEM, KEY, "{\"a\":1}");

        // Act
        manager.handleCacheUpdate(CACHE_ID, EventType.ADD_ITEM, KEY, "{\"a\":2}");
        var value = manager.getPointRead(view(CACHE_ID), view(KEY));

        // Assert
        assertEquals("{\"a\":2}", text(value));
    }

    @Test
    @DisplayName("merges a PATCH_ITEM delta onto the held buffer-backed value")
    void mergesPatchOntoHeldValue() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.handleCacheUpdate(CACHE_ID, EventType.ADD_ITEM, KEY, "{\"a\":1,\"b\":2}");

        // Act
        manager.handleCacheUpdate(CACHE_ID, EventType.PATCH_ITEM, KEY, "{\"b\":3,\"c\":4}");
        var value = manager.getPointRead(view(CACHE_ID), view(KEY));

        // Assert
        assertEquals("{\"a\":1,\"b\":3,\"c\":4}", text(value));
    }

    @Test
    @DisplayName("removes an item and clears a cache")
    void removesAndClears() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.put(CACHE_ID, KEY, "{\"a\":1}");
        manager.put(CACHE_ID, "k2", "{\"b\":2}");

        // Act
        manager.handleCacheUpdate(CACHE_ID, EventType.REMOVE_ITEM, KEY, null);
        var afterRemove = manager.getPointRead(view(CACHE_ID), view(KEY));
        manager.handleCacheUpdate(CACHE_ID, EventType.CLEAR_CACHE, null, null);
        var afterClear = manager.getPointRead(view(CACHE_ID), view("k2"));

        // Assert
        assertSame(NearCacheManager.NEAR_CACHE_MISS, afterRemove);
        assertSame(NearCacheManager.NEAR_CACHE_MISS, afterClear);
    }

    @Test
    @DisplayName("drops a cache on DELETE_CACHE")
    void dropsCacheOnDelete() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.put(CACHE_ID, KEY, "{\"a\":1}");

        // Act
        manager.handleCacheUpdate(CACHE_ID, EventType.DELETE_CACHE, null, null);

        // Assert
        assertFalse(manager.contains(CACHE_ID));
        assertSame(NearCacheManager.NEAR_CACHE_MISS, manager.getPointRead(view(CACHE_ID), view(KEY)));
    }

    @Test
    @DisplayName("exposes warm contents through the String-facing snapshot and lookup methods")
    void exposesStringFacingViews() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);
        manager.put(CACHE_ID, KEY, "{\"a\":1}");

        // Act
        var local = manager.get(CACHE_ID);
        var snapshot = local.snapshot();

        // Assert
        assertTrue(manager.contains(CACHE_ID));
        assertTrue(local.containsKey(KEY));
        assertEquals("{\"a\":1}", text(local.get(KEY)));
        assertEquals("{\"a\":1}", text(snapshot.get(KEY)));
        assertEquals(1, snapshot.size());
    }

    @Test
    @DisplayName("stores and rewrites a value supplied as a byte-view, served back on a point read")
    void storesValueFromByteView() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);

        // Act - the point read is materialised before the next update, as the single-threaded gateway does (a
        // rewrite reuses the held buffer in place, so a retained read reference would be overwritten).
        manager.putValueView(CACHE_ID, view(KEY), view("{\"a\":1}"));
        var first = text(manager.getPointRead(view(CACHE_ID), view(KEY)));
        manager.putValueView(CACHE_ID, view(KEY), view("{\"a\":2}"));
        var second = text(manager.getPointRead(view(CACHE_ID), view(KEY)));

        // Assert
        assertEquals("{\"a\":1}", first);
        assertEquals("{\"a\":2}", second);
    }

    @Test
    @DisplayName("stores a non-text value boxed as-is")
    void storesNonTextValueAsIs() {
        // Arrange
        var manager = new BytesKeyedNearCacheManager<Object>(false);

        // Act
        manager.put(CACHE_ID, KEY, 42L);
        var value = manager.getPointRead(view(CACHE_ID), view(KEY));

        // Assert
        assertEquals(42L, value);
    }
}
