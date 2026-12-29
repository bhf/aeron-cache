package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.patch.MergePatchComputer;

import java.util.ServiceLoader;

/**
 * Turns whole-value near-cache updates into merge-patch deltas for PATCH subscribers, diffed against the warm
 * local copy's previous value. The merge-patch computer is resolved from the SPI on the runtime classpath.
 */
final class NearCachePatchEmitter {

    private static final MergePatchComputer MERGE_PATCH_COMPUTER = ServiceLoader.load(MergePatchComputer.class)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No MergePatchComputer found."));

    private final NearCacheManager<Object> nearCacheManager;
    private final SubscriptionMetrics metrics;

    NearCachePatchEmitter(NearCacheManager<Object> nearCacheManager, SubscriptionMetrics metrics) {
        this.nearCacheManager = nearCacheManager;
        this.metrics = metrics;
    }

    /**
     * The warm copy's current value for a key, read before the update is applied, as the baseline to diff a full
     * update against. {@code null} when there is nothing to diff: no near cache, or no text held for the key.
     */
    String baseline(String cacheId, String key) {
        if (nearCacheManager == null) {
            return null;
        }
        var nearCache = nearCacheManager.get(cacheId);
        return nearCache == null ? null : json(nearCache.get(key));
    }

    /** The JSON text of a value, or {@code null} if it doesn't hold text. */
    static String json(Object value) {
        return switch (value) {
            case String text -> text;
            case TextValue text -> text.asText();
            case null, default -> null;
        };
    }

    /**
     * Emit a near-cache-generated update to a patch subscriber: a {@code PATCH_ITEM} delta when the warm copy
     * already held the key, otherwise a full {@code ADD_ITEM} (first-seen baseline, or fallback when no valid
     * patch could be built). Only an empty (no-change) delta is dropped, so a no-op write does not wake the
     * subscriber while a patch failure still delivers the whole value rather than leaving it stale.
     */
    void emit(KeyFilteredConsumer subscriber, StreamingUpdate out, String cacheId, Object key, String prevJson,
              String newJson, Object requestId) {
        if (prevJson == null) {
            subscriber.accept(out.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId));
            metrics.recordNearPatch("baseline");
            return;
        }
        var patch = MERGE_PATCH_COMPUTER.computeMergePatch(prevJson, newJson);
        if (patch.isDelta()) {
            subscriber.accept(out.set(cacheId, CacheUpdateEvent.EventType.PATCH_ITEM, key, patch.delta(), requestId));
            metrics.recordNearPatch("delta");
        } else if (patch.isFailed()) {
            subscriber.accept(out.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId));
            metrics.recordNearPatch("full_fallback");
        } else {
            metrics.recordNearPatch("suppressed");
        }
    }
}
