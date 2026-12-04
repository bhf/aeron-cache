package com.bhf.aeroncache.codecs;

import com.bhf.aeroncache.models.PendingRemove;
import com.bhf.aeroncache.services.integrity.NoOpMultiTypeStreamingHasher;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.cluster.service.Cluster;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.collections.Long2ObjectHashMap;
import org.agrona.concurrent.IdleStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@DisplayName("ReusableStringTimersCodec")
class ReusableStringTimersCodecTest {

    private final ReusableStringTimersCodec codec = new ReusableStringTimersCodec(new NoOpMultiTypeStreamingHasher<>());

    private Cluster cluster;

    @BeforeEach
    void setUp() {
        cluster = Mockito.mock(Cluster.class);
        when(cluster.idleStrategy()).thenReturn(Mockito.mock(IdleStrategy.class));
    }

    @Test
    @DisplayName("encode then decode recovers a single pending timer")
    void roundTripsSingleTimer() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        int written = codec.encodeCacheTimer(buffer, 0, 7L, ReusableString.build("key-1"),
                ReusableString.build("cache-1"), 123_456L);
        var pendingRemoves = new Long2ObjectHashMap<PendingRemove<ReusableString, ReusableString>>();
        codec.decodeCacheTimers(1, pendingRemoves, buffer, 0, cluster);

        // Assert
        var pending = pendingRemoves.get(7L);
        assertEquals(1, pendingRemoves.size());
        assertEquals(7L, pending.getTimerCorrelationId());
        assertEquals("key-1", pending.getKeyToRemove().value());
        assertEquals("cache-1", pending.getCacheToRemoveOn().value());
        assertEquals(123_456L, pending.getDeadline());
        // correlationId(8) + key(4+5) + cacheId(4+7) + deadline(8) + hash(8)
        assertEquals(8 + 4 + 5 + 4 + 7 + 8 + 8, written);
    }

    @Test
    @DisplayName("encode then decode recovers multiple pending timers written back to back")
    void roundTripsMultipleTimers() {
        // Arrange
        MutableDirectBuffer buffer = new ExpandableArrayBuffer();

        // Act
        int offset = 0;
        offset += codec.encodeCacheTimer(buffer, offset, 1L, ReusableString.build("k1"), ReusableString.build("c1"), 10L);
        codec.encodeCacheTimer(buffer, offset, 2L, ReusableString.build("k2"), ReusableString.build("c2"), 20L);

        var pendingRemoves = new Long2ObjectHashMap<PendingRemove<ReusableString, ReusableString>>();
        codec.decodeCacheTimers(2, pendingRemoves, buffer, 0, cluster);

        // Assert
        assertEquals(2, pendingRemoves.size());
        assertEquals("c1", pendingRemoves.get(1L).getCacheToRemoveOn().value());
        assertEquals(10L, pendingRemoves.get(1L).getDeadline());
        assertEquals("k2", pendingRemoves.get(2L).getKeyToRemove().value());
        assertEquals(20L, pendingRemoves.get(2L).getDeadline());
    }
}
