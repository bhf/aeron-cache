package com.bhf.aeroncache.services.integrity;

import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.concurrent.UnsafeBuffer;

/**
 * Adds cache keys and values to a {@link StreamingHasher} in their textual form, however they are held. Bytes and
 * counters are added without creating a String. Not thread-safe.
 */
public final class EntryHasher {

    private static final int MAX_LONG_DIGITS = 20;

    private final StreamingHasher<String> hasher;
    private final UnsafeBuffer digits = new UnsafeBuffer(new byte[MAX_LONG_DIGITS]);

    public EntryHasher(StreamingHasher<String> hasher) {
        this.hasher = hasher;
    }

    public void reset() {
        hasher.reset();
    }

    public long getHash() {
        return hasher.getHash();
    }

    public void addEntry(Object key, Object value) {
        add(key);
        add(value);
    }

    private void addNumber(long number) {
        hasher.addToHash(digits, 0, digits.putLongAscii(0, number));
    }

    private void add(Object item) {
        if (item instanceof ReusableBytes bytes) {
            hasher.addToHash(bytes.buffer(), bytes.byteOffset(), bytes.length());
        } else if (item instanceof ReusableLong number) {
            addNumber(number.longValue());
        } else if (item instanceof Long number) {
            addNumber(number);
        } else {
            hasher.addToHash(String.valueOf(item));
        }
    }
}
