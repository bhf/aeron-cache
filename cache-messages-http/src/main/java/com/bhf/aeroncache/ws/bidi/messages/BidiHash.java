package com.bhf.aeroncache.ws.bidi.messages;

import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.dslplatform.json.CompiledJson;

/**
 * The content hash of a cache/counter cache, sent in response to a getCacheHash command.
 *
 * <p>The JSON mirror of the gateway's {@code GatewayHash}. Mirrors the cluster {@code CacheHashResult}: a
 * single frame carrying the cache's content hash, recomputed by the cluster (or the near cache) only when
 * stale.</p>
 *
 * @param type          the frame discriminator; always {@link BidiServerMessage#HASH}.
 * @param correlationId the correlation id echoed from the originating command.
 * @param status        the operation status.
 * @param cacheId       the cache the hash belongs to.
 * @param hash          the content hash, computed in canonical (sorted-key) order.
 */
@CompiledJson
public record BidiHash(String type,
                       String correlationId,
                       CacheOperationStatus status,
                       String cacheId,
                       long hash) implements BidiServerMessage {

    /**
     * Build a hash frame, normalising a {@code null} status to {@link CacheOperationStatus#NONE}.
     *
     * @param correlationId the correlation id to echo.
     * @param status        the operation status.
     * @param cacheId       the cache the hash belongs to.
     * @param hash          the content hash.
     * @return the frame.
     */
    public static BidiHash of(String correlationId, CacheOperationStatus status, String cacheId, long hash) {
        return new BidiHash(HASH, correlationId,
                status == null ? CacheOperationStatus.NONE : status, cacheId, hash);
    }
}
