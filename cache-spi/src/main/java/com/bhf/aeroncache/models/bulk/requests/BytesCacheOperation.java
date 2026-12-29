package com.bhf.aeroncache.models.bulk.requests;

import org.agrona.DirectBuffer;

/**
 * A {@link CacheOperation} that holds its ids, key and value as UTF-8 bytes, so it can be encoded without them ever
 * becoming Strings. Each view starts at offset 0 and its capacity is the field's length, {@code 0} when absent. The
 * views are only valid until the operation is next populated, or the bytes of another in the same request are read.
 */
public interface BytesCacheOperation extends CacheOperation {

    DirectBuffer requestIdBytes();

    DirectBuffer cacheIdBytes();

    DirectBuffer keyBytes();

    DirectBuffer valueBytes();
}
