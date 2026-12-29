package com.bhf.aeroncache.services.integrity;

import org.agrona.concurrent.UnsafeBuffer;

import java.util.Arrays;
import java.util.Map;

/**
 * Helpers for computing a content hash over a plain map of entries, in the same canonical (sorted-key)
 * order and per-entry rendering the cluster uses for its own {@link StreamingHasher}-based cache hash.
 *
 * <p>Keeping the order and rendering identical is what lets a near cache's locally computed hash be
 * compared directly against the authoritative cluster hash: entries are visited in natural key order and
 * each key and value is fed to the hasher as its string form.
 */
public final class ContentHashes {

    private static final int MAX_LONG_DIGITS = 20;

    private ContentHashes() {
    }

    /**
     * Hash the given entries with the supplied streaming hasher. The hasher is reset first, then every
     * entry is fed in ascending key order as {@code key} followed by {@code String.valueOf(value)}.
     *
     * @param entries the entries to hash (keys are strings; values are rendered with {@code String.valueOf}).
     * @param hasher  the streaming hasher to use; its state is reset before hashing.
     * @return the resulting hash.
     */
    public static long hashOf(Map<String, ?> entries, StreamingHasher<String> hasher) {
        hasher.reset();
        final String[] keys = entries.keySet().toArray(new String[0]);
        Arrays.sort(keys);
        final UnsafeBuffer digits = new UnsafeBuffer(new byte[MAX_LONG_DIGITS]);
        for (final String key : keys) {
            final Object value = entries.get(key);
            // A live map may have lost the key since it was listed
            if (value != null || entries.containsKey(key)) {
                hasher.addToHash(key);
                if (value instanceof Long number) {
                    // The same digits String.valueOf gives, without a String per counter
                    hasher.addToHash(digits, 0, digits.putLongAscii(0, number));
                } else {
                    hasher.addToHash(String.valueOf(value));
                }
            }
        }
        return hasher.getHash();
    }
}
