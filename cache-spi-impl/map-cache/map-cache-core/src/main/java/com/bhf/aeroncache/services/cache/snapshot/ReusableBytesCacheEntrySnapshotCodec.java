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
 * <p>The snapshot layout (length-prefixed UTF-8 key/value followed by an 8-byte hash) is identical to
 * {@link ReusableStringCacheEntrySnapshotCodec}, so snapshots are interchangeable between the two. This
 * variant takes a zero-copy path on the hot serialize side: because {@link ReusableBytes} already holds
 * the UTF-8 bytes, it writes the length prefix and copies the raw bytes straight into the snapshot
 * buffer rather than round-tripping bytes -> String -> bytes via {@code putStringUtf8}.</p>
 */
@Log4j2
@RequiredArgsConstructor
public class ReusableBytesCacheEntrySnapshotCodec implements CacheEntrySnapshotCodec<ReusableBytes, ReusableBytes> {

    private final StreamingHasher<String> hasher;

    @Override
    public int serializeCacheEntry(ReusableBytes key, ReusableBytes value, MutableDirectBuffer buffer, int offset) {
        int written = 0;
        hasher.reset();
        hasher.addToHash(key.buffer(), key.byteOffset(), key.length())
                .addToHash(value.buffer(), value.byteOffset(), value.length());
        long hash = hasher.getHash();
        written += writeBytes(buffer, offset + written, key);
        written += writeBytes(buffer, offset + written, value);
        buffer.putLong(offset + written, hash);
        written += 8;
        if (log.isDebugEnabled()) {
            log.debug("Encoding key={}, value={}", key.asString(), value.asString());
        }
        return written + offset;
    }

    /**
     * Write {@code bytes} in the same length-prefixed UTF-8 layout {@link MutableDirectBuffer#putStringUtf8}
     * produces (a 4-byte length in the buffer's byte order followed by the raw bytes), but straight from the
     * owned buffer with no intermediate {@link String} or re-encode. Returns the number of bytes written.
     */
    private static int writeBytes(MutableDirectBuffer buffer, int offset, ReusableBytes bytes) {
        int length = bytes.length();
        buffer.putInt(offset, length);
        if (length > 0) {
            buffer.putBytes(offset + Integer.BYTES, bytes.buffer(), bytes.byteOffset(), length);
        }
        return Integer.BYTES + length;
    }

    @Override
    public int deserializeCacheEntry(DirectBuffer buffer, int offset, Map<ReusableBytes, ReusableBytes> cache) {
        int read = 0;

        int keyLength = buffer.getInt(offset + read);
        read += Integer.BYTES;
        int keyBytes = keyLength == -1 ? 0 : keyLength;
        int keyOffset = offset + read;
        var k = new ReusableBytes();
        k.copyFrom(buffer, keyOffset, keyBytes);
        read += keyBytes;

        int valueLength = buffer.getInt(offset + read);
        read += Integer.BYTES;
        int valueBytes = valueLength == -1 ? 0 : valueLength;
        int valueOffset = offset + read;
        var v = new ReusableBytes();
        v.copyFrom(buffer, valueOffset, valueBytes);
        read += valueBytes;

        cache.put(k, v);

        long recordedHash = buffer.getLong(offset + read);
        read += 8;

        hasher.reset();
        hasher.addToHash(buffer, keyOffset, keyBytes).addToHash(buffer, valueOffset, valueBytes);
        long recalculatedHash = hasher.getHash();

        if (log.isDebugEnabled()) {
            log.debug("Decoded key: {}, value: {}, hash: {}, recalculated hash: {}",
                    k.asString(), v.asString(), recordedHash, recalculatedHash);
        }

        if (recordedHash != recalculatedHash) {
            log.warn("Mismatch between recorded hash: {} and recalculated hash: {}, Decoded key: {}, " +
                    "value: {}, hash: {}, recalculated hash: {}", recordedHash, recalculatedHash,
                    k.asString(), v.asString(), recordedHash, recalculatedHash);
        }

        return offset + read;
    }

    @Override
    public Comparator<ReusableBytes> getKeyComparator() {
        return Comparator.naturalOrder();
    }
}
