package com.bhf.aeroncache.codecs;

import com.bhf.aeroncache.models.PendingRemove;
import com.bhf.aeroncache.services.integrity.MultiTypeStreamingHasher;
import com.bhf.aeroncache.types.ReusableBytes;
import io.aeron.cluster.service.Cluster;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.collections.Long2ObjectHashMap;

/**
 * Buffer-backed counterpart to {@link ReusableStringTimersCodec}. The timers buffer layout is
 * unchanged (length-prefixed UTF-8 key and cache id interleaved with longs); only the in-memory type
 * differs. Timers are an internal snapshot concern, so the String bridge is used.
 */
@RequiredArgsConstructor
@Log4j2
public class ReusableBytesTimersCodec implements CacheTimersCodec<ReusableBytes, ReusableBytes> {

    private final MultiTypeStreamingHasher<String, Long> hasher;

    @Override
    public int encodeCacheTimer(MutableDirectBuffer timersBuffer, int offset, long timerCorrelationId, ReusableBytes key, ReusableBytes cacheId, long deadline) {
        int startOffset = offset;

        timersBuffer.putLong(offset, timerCorrelationId);
        offset += 8;

        var itemKey = key.asString();
        offset += timersBuffer.putStringUtf8(offset, itemKey);
        var timerCacheId = cacheId.asString();
        offset += timersBuffer.putStringUtf8(offset, timerCacheId);

        timersBuffer.putLong(offset, deadline);
        offset += 8;

        hasher.reset();
        hasher.addFirstTypeToHash(itemKey).addFirstTypeToHash(timerCacheId).addSecondTypeToHash(timerCorrelationId).addSecondTypeToHash(deadline);
        long hash = hasher.getHash();

        timersBuffer.putLong(offset, hash);
        offset += 8;

        return offset - startOffset;
    }

    @Override
    public void decodeCacheTimers(int timersSize, Long2ObjectHashMap<PendingRemove<ReusableBytes, ReusableBytes>> pendingRemoves, DirectBuffer buffer, int offset, Cluster cluster) {
        for (int i = 0; i < timersSize; i++) {
            long timerCorrelationId = buffer.getLong(offset);
            offset += 8;

            var keyLength = buffer.getInt(offset);
            var keyStr = buffer.getStringUtf8(offset);
            offset += 4 + keyLength;

            var cacheIdLength = buffer.getInt(offset);
            var cacheIdStr = buffer.getStringUtf8(offset);
            offset += 4 + cacheIdLength;

            long deadline = buffer.getLong(offset);
            offset += 8;

            long recordedHash = buffer.getLong(offset);
            offset += 8;

            ReusableBytes key = new ReusableBytes();
            key.copyFrom(keyStr);

            ReusableBytes cacheId = new ReusableBytes();
            cacheId.copyFrom(cacheIdStr);

            hasher.reset();
            hasher.addFirstTypeToHash(keyStr).addFirstTypeToHash(cacheIdStr).addSecondTypeToHash(timerCorrelationId).addSecondTypeToHash(deadline);
            var recalculatedHash = hasher.getHash();

            if (recordedHash != recalculatedHash) {
                log.warn("Recorded hash {} not the same as calculated hash {}, cache {}, " +
                        "key {}, timer ID {}", recordedHash, recalculatedHash, cacheIdStr, keyStr, timerCorrelationId);
            }

            PendingRemove<ReusableBytes, ReusableBytes> pendingRemove = new PendingRemove<>(timerCorrelationId, cacheId, key, deadline);

            pendingRemoves.put(timerCorrelationId, pendingRemove);

            if (i % 100 == 0) {
                cluster.idleStrategy().idle();
            }
        }
    }
}
