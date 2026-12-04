package com.bhf.aeroncache.services.cache.snapshot;

import com.bhf.aeroncache.services.integrity.NoOpStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("ReusableStringCacheIdSnapshotCodec")
class ReusableStringCacheIdSnapshotCodecTest {

    private final ReusableStringCacheIdSnapshotCodec codec =
            new ReusableStringCacheIdSnapshotCodec(new NoOpStreamingHasher<>());

    @Test
    @DisplayName("serialize then deserialize recovers the cache id")
    void roundTrips() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();
        var cacheId = ReusableString.build("orders");

        // Act
        int end = codec.serializeCacheId(cacheId, buffer, 0);
        var decoded = new ReusableString();
        int readEnd = codec.deserializeCacheId(buffer, 0, decoded);

        // Assert
        assertEquals("orders", decoded.value());
        assertEquals(end, readEnd);
    }

    @Test
    @DisplayName("serialize honours a non-zero start offset")
    void roundTripsAtOffset() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();
        var cacheId = ReusableString.build("trades");

        // Act
        int end = codec.serializeCacheId(cacheId, buffer, 16);
        var decoded = new ReusableString();
        int readEnd = codec.deserializeCacheId(buffer, 16, decoded);

        // Assert
        assertEquals("trades", decoded.value());
        assertEquals(end, readEnd);
    }

    @Test
    @DisplayName("deserialize clears any prior value in the target before copying")
    void clearsTargetBeforeCopy() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();
        codec.serializeCacheId(ReusableString.build("ab"), buffer, 0);
        var decoded = ReusableString.build("a-much-longer-stale-value");

        // Act
        codec.deserializeCacheId(buffer, 0, decoded);

        // Assert
        assertEquals("ab", decoded.value());
    }
}
