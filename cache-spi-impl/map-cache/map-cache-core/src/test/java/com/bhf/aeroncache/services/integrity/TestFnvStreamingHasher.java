package com.bhf.aeroncache.services.integrity;

import org.agrona.DirectBuffer;

import java.nio.charset.StandardCharsets;

/**
 * A small, deterministic, order-sensitive streaming hasher for tests (FNV-1a over the UTF-8 bytes of each
 * item, with longs folded in byte by byte). The production code wires a {@link NoOpStreamingHasher} for
 * now, which hashes everything to {@code 0}; tests use this instead so hash values are meaningful and the
 * ordering/invalidation behaviour can actually be asserted.
 *
 * <p>Also counts {@link #reset()} calls so a test can assert that a cached hash is not recomputed when the
 * cache has not changed.
 */
public class TestFnvStreamingHasher implements StreamingHasher<String> {

    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private long hash = FNV_OFFSET;
    private int resets = 0;

    @Override
    public StreamingHasher<String> addToHash(String item) {
        byte[] bytes = item.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            hash ^= (b & 0xff);
            hash *= FNV_PRIME;
        }
        // Separator so that {"ab","c"} and {"a","bc"} do not collide.
        hash ^= 0xff;
        hash *= FNV_PRIME;
        return this;
    }

    @Override
    public StreamingHasher<String> addToHash(DirectBuffer buffer, int offset, int length) {
        // Must match addToHash(String) byte-for-byte: FNV-1a over the UTF-8 bytes plus the separator.
        for (int i = 0; i < length; i++) {
            hash ^= (buffer.getByte(offset + i) & 0xff);
            hash *= FNV_PRIME;
        }
        hash ^= 0xff;
        hash *= FNV_PRIME;
        return this;
    }

    @Override
    public StreamingHasher<String> addToHash(long item) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            hash ^= ((item >>> shift) & 0xff);
            hash *= FNV_PRIME;
        }
        return this;
    }

    @Override
    public void reset() {
        hash = FNV_OFFSET;
        resets++;
    }

    @Override
    public long getHash() {
        return hash;
    }

    /**
     * @return the number of times {@link #reset()} has been called, i.e. how many times a hash has been
     * computed from scratch.
     */
    public int getResets() {
        return resets;
    }
}
