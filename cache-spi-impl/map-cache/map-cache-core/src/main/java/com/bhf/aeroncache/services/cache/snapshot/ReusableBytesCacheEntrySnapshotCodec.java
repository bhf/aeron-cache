package com.bhf.aeroncache.services.cache.snapshot;

import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.Comparator;
import java.util.Map;

/**
 * Buffer-backed counterpart to {@link ReusableStringCacheEntrySnapshotCodec}.
 *
 * <p>The snapshot layout (length-prefixed UTF-8 key/value followed by an 8-byte hash) is unchanged;
 * this variant only differs in the in-memory type it decodes into. Snapshots are an internal,
 * rarely-exercised format, so the simple String bridge is used rather than a zero-copy path.</p>
 */
@Log4j2
@RequiredArgsConstructor
public class ReusableBytesCacheEntrySnapshotCodec implements CacheEntrySnapshotCodec<ReusableBytes, ReusableBytes> {

    private final StreamingHasher<String> hasher;

    @Override
    public int serializeCacheEntry(ReusableBytes key, ReusableBytes value, MutableDirectBuffer buffer, int offset) {
        int written = 0;
        var itemKey = key.asString();
        var itemValue = value.asString();
        hasher.reset();
        hasher.addToHash(itemKey).addToHash(itemValue);
        long hash = hasher.getHash();
        written += buffer.putStringUtf8(offset + written, itemKey);
        written += buffer.putStringUtf8(offset + written, itemValue);
        buffer.putLong(offset + written, hash);
        written += 8;
        log.debug("Encoding key=" + itemKey + ", value=" + itemValue);
        return written + offset;
    }

    @Override
    public int deserializeCacheEntry(DirectBuffer buffer, int offset, Map<ReusableBytes, ReusableBytes> cache) {
        int read = 0;
        var key = buffer.getStringUtf8(offset + read);
        int keyLength = buffer.getInt(offset + read);
        read += (keyLength == -1 ? 0 : keyLength) + 4;

        var value = buffer.getStringUtf8(offset + read);
        int valueLength = buffer.getInt(offset + read);
        read += (valueLength == -1 ? 0 : valueLength) + 4;

        var k = new ReusableBytes();
        k.copyFrom(key);
        var v = new ReusableBytes();
        v.copyFrom(value);
        cache.put(k, v);

        long recordedHash = buffer.getLong(offset + read);
        read += 8;

        hasher.reset();
        hasher.addToHash(key).addToHash(value);
        long recalculatedHash = hasher.getHash();

        log.debug("Decoded key: {}, value: {}, hash: {}, recalculated hash: {}", key, value, recordedHash, recalculatedHash);

        if (recordedHash != recalculatedHash) {
            log.warn("Mismatch between recorded hash: {} and recalculated hash: {}, Decoded key: {}, " +
                    "value: {}, hash: {}, recalculated hash: {}", recordedHash, recalculatedHash,
                    key, value, recordedHash, recalculatedHash);
        }

        return offset + read;
    }

    @Override
    public Comparator<ReusableBytes> getKeyComparator() {
        return Comparator.comparing(ReusableBytes::toString);
    }
}
