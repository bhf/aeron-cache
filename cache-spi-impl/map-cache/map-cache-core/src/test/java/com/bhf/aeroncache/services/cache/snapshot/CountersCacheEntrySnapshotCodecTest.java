package com.bhf.aeroncache.services.cache.snapshot;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("CountersCacheEntrySnapshotCodec")
class CountersCacheEntrySnapshotCodecTest {

    private final CountersCacheEntrySnapshotCodec codec =
            new CountersCacheEntrySnapshotCodec(new NoOpStreamingHasher<>());

    @Test
    @DisplayName("serialize then deserialize recovers the counter key and value")
    void roundTrips() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();
        var value = new ReusableLong();
        value.copyFrom(42L);

        // Act
        int end = codec.serializeCacheEntry(ReusableString.build("hits"), value, buffer, 0);
        Map<ReusableString, ReusableLong> cache = new HashMap<>();
        int readEnd = codec.deserializeCacheEntry(buffer, 0, cache);

        // Assert
        assertEquals(end, readEnd);
        assertEquals(1, cache.size());
        assertEquals(42L, cache.get(ReusableString.build("hits")).value());
    }

    @Test
    @DisplayName("consecutive entries can be written and read back from a shared buffer")
    void roundTripsConsecutiveEntries() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();
        var first = new ReusableLong();
        first.copyFrom(1L);
        var second = new ReusableLong();
        second.copyFrom(2L);

        // Act
        int afterFirst = codec.serializeCacheEntry(ReusableString.build("a"), first, buffer, 0);
        int afterSecond = codec.serializeCacheEntry(ReusableString.build("b"), second, buffer, afterFirst);

        Map<ReusableString, ReusableLong> cache = new HashMap<>();
        int readFirst = codec.deserializeCacheEntry(buffer, 0, cache);
        int readSecond = codec.deserializeCacheEntry(buffer, readFirst, cache);

        // Assert
        assertEquals(afterFirst, readFirst);
        assertEquals(afterSecond, readSecond);
        assertEquals(1L, cache.get(ReusableString.build("a")).value());
        assertEquals(2L, cache.get(ReusableString.build("b")).value());
    }

    @Test
    @DisplayName("key comparator orders counter ids lexicographically by value")
    void keyComparatorOrdersByValue() {
        // Act
        var comparator = codec.getKeyComparator();

        // Assert
        assertTrue(comparator.compare(ReusableString.build("a"), ReusableString.build("b")) < 0);
        assertEquals(0, comparator.compare(ReusableString.build("x"), ReusableString.build("x")));
    }
}
