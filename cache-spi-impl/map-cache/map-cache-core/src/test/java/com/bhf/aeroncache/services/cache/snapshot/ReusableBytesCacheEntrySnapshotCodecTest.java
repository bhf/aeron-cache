package com.bhf.aeroncache.services.cache.snapshot;

import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.services.integrity.TestFnvStreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ReusableBytesCacheEntrySnapshotCodec")
class ReusableBytesCacheEntrySnapshotCodecTest {

    private ReusableBytesCacheEntrySnapshotCodec codec() {
        return new ReusableBytesCacheEntrySnapshotCodec(new NoOpStreamingHasher<>());
    }

    @Test
    @DisplayName("serialize then deserialize recovers the key and value")
    void roundTrips() {
        // Arrange
        var codec = codec();
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        int end = codec.serializeCacheEntry(ReusableBytes.build("hits"), ReusableBytes.build("42"), buffer, 0);
        Map<ReusableBytes, ReusableBytes> cache = new HashMap<>();
        int readEnd = codec.deserializeCacheEntry(buffer, 0, cache);

        // Assert
        assertEquals(end, readEnd);
        assertEquals(1, cache.size());
        assertEquals(ReusableBytes.build("42"), cache.get(ReusableBytes.build("hits")));
    }

    @Test
    @DisplayName("consecutive entries can be written and read back from a shared buffer")
    void roundTripsConsecutiveEntries() {
        // Arrange
        var codec = codec();
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        int afterFirst = codec.serializeCacheEntry(ReusableBytes.build("a"), ReusableBytes.build("1"), buffer, 0);
        int afterSecond = codec.serializeCacheEntry(ReusableBytes.build("b"), ReusableBytes.build("2"), buffer, afterFirst);

        Map<ReusableBytes, ReusableBytes> cache = new HashMap<>();
        int readFirst = codec.deserializeCacheEntry(buffer, 0, cache);
        int readSecond = codec.deserializeCacheEntry(buffer, readFirst, cache);

        // Assert
        assertEquals(afterFirst, readFirst);
        assertEquals(afterSecond, readSecond);
        assertEquals(ReusableBytes.build("1"), cache.get(ReusableBytes.build("a")));
        assertEquals(ReusableBytes.build("2"), cache.get(ReusableBytes.build("b")));
    }

    @Test
    @DisplayName("multi-byte UTF-8 and empty values round-trip")
    void roundTripsUtf8AndEmpty() {
        // Arrange
        var codec = codec();
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        int afterFirst = codec.serializeCacheEntry(ReusableBytes.build("café"), ReusableBytes.build("日本語"), buffer, 0);
        int afterSecond = codec.serializeCacheEntry(ReusableBytes.build("empty"), ReusableBytes.build(""), buffer, afterFirst);

        Map<ReusableBytes, ReusableBytes> cache = new HashMap<>();
        int readFirst = codec.deserializeCacheEntry(buffer, 0, cache);
        int readSecond = codec.deserializeCacheEntry(buffer, readFirst, cache);

        // Assert
        assertEquals(afterFirst, readFirst);
        assertEquals(afterSecond, readSecond);
        assertEquals(ReusableBytes.build("日本語"), cache.get(ReusableBytes.build("café")));
        assertEquals(ReusableBytes.build(""), cache.get(ReusableBytes.build("empty")));
        assertTrue(cache.get(ReusableBytes.build("empty")).isEmpty());
    }

    @Test
    @DisplayName("writes the identical wire layout to the String codec for the same content")
    void wireCompatibleWithStringCodec() {
        // Arrange: NoOp hasher so both codecs write the same zero hash, isolating the key/value layout.
        var bytesCodec = codec();
        var stringCodec = new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>());
        MutableDirectBuffer bytesBuffer = new ExpandableArrayBuffer();
        MutableDirectBuffer stringBuffer = new ExpandableArrayBuffer();

        // Act
        int bytesEnd = bytesCodec.serializeCacheEntry(
                ReusableBytes.build("café"), ReusableBytes.build("日本語"), bytesBuffer, 0);
        int stringEnd = stringCodec.serializeCacheEntry(
                ReusableString.build("café"), ReusableString.build("日本語"), stringBuffer, 0);

        // Assert
        assertEquals(stringEnd, bytesEnd);
        byte[] fromBytes = new byte[bytesEnd];
        byte[] fromString = new byte[stringEnd];
        bytesBuffer.getBytes(0, fromBytes);
        stringBuffer.getBytes(0, fromString);
        assertArrayEquals(fromString, fromBytes);
    }

    @Test
    @DisplayName("a snapshot written by the String codec is readable by the bytes codec")
    void readsStringCodecOutput() {
        // Arrange
        var bytesCodec = codec();
        var stringCodec = new ReusableStringCacheEntrySnapshotCodec(new NoOpStreamingHasher<>());
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        stringCodec.serializeCacheEntry(ReusableString.build("key"), ReusableString.build("value"), buffer, 0);
        Map<ReusableBytes, ReusableBytes> cache = new HashMap<>();
        bytesCodec.deserializeCacheEntry(buffer, 0, cache);

        // Assert
        assertEquals(ReusableBytes.build("value"), cache.get(ReusableBytes.build("key")));
    }

    @Test
    @DisplayName("hashes the raw bytes identically to the String path")
    void hashMatchesStringPath() {
        // Arrange: a real (non-NoOp) hasher so the recorded hash is meaningful on both paths.
        var bytesCodec = new ReusableBytesCacheEntrySnapshotCodec(new TestFnvStreamingHasher());
        var stringCodec = new ReusableStringCacheEntrySnapshotCodec(new TestFnvStreamingHasher());
        MutableDirectBuffer bytesBuffer = new ExpandableArrayBuffer();
        MutableDirectBuffer stringBuffer = new ExpandableArrayBuffer();

        // Act
        int bytesEnd = bytesCodec.serializeCacheEntry(
                ReusableBytes.build("café"), ReusableBytes.build("日本語"), bytesBuffer, 0);
        int stringEnd = stringCodec.serializeCacheEntry(
                ReusableString.build("café"), ReusableString.build("日本語"), stringBuffer, 0);

        // Assert: the trailing 8-byte hash (and therefore the whole record) matches.
        assertEquals(stringEnd, bytesEnd);
        assertEquals(stringBuffer.getLong(stringEnd - Long.BYTES), bytesBuffer.getLong(bytesEnd - Long.BYTES));
    }

    @Test
    @DisplayName("key comparator orders keys lexicographically by unsigned bytes")
    void keyComparatorOrdersByBytes() {
        // Act
        var comparator = codec().getKeyComparator();

        // Assert
        assertTrue(comparator.compare(ReusableBytes.build("a"), ReusableBytes.build("b")) < 0);
        assertEquals(0, comparator.compare(ReusableBytes.build("x"), ReusableBytes.build("x")));
    }
}
