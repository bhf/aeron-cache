package com.bhf.aeroncache.services.integrity;

import org.agrona.DirectBuffer;

/**
 * Interface for stream based hashing - useful for data integrity checks.
 *
 * @param <CT> Canonical type we're creating the hash on.
 */
public interface StreamingHasher<CT> {

    /**
     * Add the item to the calculation of the hash.
     * @param item The item to add.
     *
     * @return Fluent reference.
     */
    StreamingHasher<CT> addToHash(CT item);

    StreamingHasher<CT> addToHash(long item);

    /**
     * Add a region of raw UTF-8 bytes to the hash without going through a {@link String}. Must fold the
     * bytes in exactly as {@link #addToHash(Object)} would fold in the UTF-8 encoding of the equivalent
     * {@code CT}, so a bytes-backed caller and a {@code CT}-backed caller produce the same hash.
     *
     * @param buffer the buffer holding the bytes.
     * @param offset the offset of the first byte.
     * @param length the number of bytes to add.
     *
     * @return Fluent reference.
     */
    StreamingHasher<CT> addToHash(DirectBuffer buffer, int offset, int length);

    /**
     * Reset the state of the hasher.
     */
    void reset();

    /**
     * Get the hash as a long.
     *
     * @return Long representation of the hash so far.
     */
    long getHash();
}
