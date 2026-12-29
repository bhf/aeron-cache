package com.bhf.aeroncache.gateway.services.near;

import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.services.integrity.ContentHashes;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class NearEntriesTest {

    @Test
    @DisplayName("Should hash text and counters as the cluster would, over successive reads")
    void shouldHashLikePlainEntries() {
        var sut = new NearEntries();
        for (Map<String, Object> entries : java.util.List.<Map<String, Object>>of(
                Map.of("b", "two", "a", "one", "clé", "é", "\ue000", "x", "😀", "y"),
                Map.of("n", -42L, "m", Long.MIN_VALUE), Map.of())) {

            sut.copyFrom(holding(entries));

            assertEquals(entries.size(), sut.size());
            assertEquals(ContentHashes.hashOf(entries, new RecordingHasher()), sut.hash(new RecordingHasher()));
        }
    }

    /** Holds text as bytes, like the gateway's near cache. */
    @SuppressWarnings("unchecked")
    private static NearCache<String, Object> holding(Map<String, Object> entries) {
        NearCache<String, Object> cache = mock(NearCache.class);
        doAnswer(call -> {
            BiConsumer<Object, Object> visitor = call.getArgument(0);
            entries.forEach((key, value) -> visitor.accept(ReusableBytes.build(key),
                    value instanceof String text ? ReusableBytes.build(text) : value));
            return null;
        }).when(cache).forEachHeld(any());
        return cache;
    }

    /** Hashes the text it was given, so order and content both count. */
    private static final class RecordingHasher implements StreamingHasher<String> {
        private final StringBuilder text = new StringBuilder();

        @Override
        public StreamingHasher<String> addToHash(String item) {
            text.append(item).append('|');
            return this;
        }

        @Override
        public StreamingHasher<String> addToHash(long item) {
            return addToHash(Long.toString(item));
        }

        @Override
        public StreamingHasher<String> addToHash(DirectBuffer buffer, int offset, int length) {
            return addToHash(buffer.getStringWithoutLengthUtf8(offset, length));
        }

        @Override
        public void reset() {
            text.setLength(0);
        }

        @Override
        public long getHash() {
            return text.toString().hashCode();
        }
    }
}
