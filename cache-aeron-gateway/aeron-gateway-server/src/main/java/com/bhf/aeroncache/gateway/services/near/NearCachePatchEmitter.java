package com.bhf.aeroncache.gateway.services.near;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.gateway.metrics.NearPatchOutcome;
import com.bhf.aeroncache.gateway.model.GatewayStreamUpdate;

import com.bhf.aeroncache.gateway.model.KeyFilteredConsumer;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.patch.MergePatchComputer;

import java.util.ServiceLoader;
import java.util.function.Consumer;

/**
 * Turns whole-value updates into merge-patch deltas for patch-generating subscribers, diffed against the warm local
 * copy's previous value. The merge-patch computer is resolved from the SPI on the runtime classpath.
 */
public final class NearCachePatchEmitter {

    private static final MergePatchComputer MERGE_PATCH_COMPUTER = ServiceLoader.load(MergePatchComputer.class)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No MergePatchComputer found."));

    private final NearCacheManager<Object> nearCacheManager;
    private final Consumer<NearPatchOutcome> onOutcome;

    public NearCachePatchEmitter(NearCacheManager<Object> nearCacheManager, Consumer<NearPatchOutcome> onOutcome) {
        this.nearCacheManager = nearCacheManager;
        this.onOutcome = onOutcome;
    }

    /**
     * The warm copy's current JSON for a key, to diff an update against. Must be read before the near cache session
     * overwrites it with the new value. {@code null} for a cluster patch, no near cache, or no JSON held for the key.
     */
    public String baseline(boolean fromClusterPatch, Reusable<?> cacheId, Reusable<?> key) {
        if (fromClusterPatch || nearCacheManager == null) {
            return null;
        }
        var nearCache = nearCacheManager.get(text(cacheId));
        if (nearCache == null) {
            return null;
        }
        // The held value is byte-backed (ReusableBytes) under the gateway's byte-keyed near cache, or a String under
        // the String-keyed one; either is rendered to its JSON text to diff the update against. Null for anything else.
        // The patch path (only taken when a subscriber wants deltas) looks the key up by its String form.
        final Object held = nearCache.get(text(key));
        if (held instanceof com.bhf.aeroncache.types.ReusableBytes bytes) {
            return bytes.asString();
        }
        return held instanceof String json ? json : null;
    }

    /**
     * Send a subscriber a merge-patch delta from the previous value, or the whole value when the key is new
     * (baseline) or no valid patch can be built (fallback). An empty delta is suppressed. {@code carrier} must be
     * the update flyweight owned by the calling thread.
     */
    public void emit(KeyFilteredConsumer subscriber, GatewayStreamUpdate carrier, Reusable<?> cacheId, Reusable<?> key,
                     String previousJson, String newJson, RequestId requestId) {
        if (previousJson == null) {
            send(subscriber, carrier, CacheUpdateEvent.EventType.ADD_ITEM, cacheId, key, newJson, requestId,
                    NearPatchOutcome.BASELINE);
            return;
        }
        var patch = MERGE_PATCH_COMPUTER.computeMergePatch(previousJson, newJson);
        if (patch.isDelta()) {
            send(subscriber, carrier, CacheUpdateEvent.EventType.PATCH_ITEM, cacheId, key, patch.delta(), requestId,
                    NearPatchOutcome.DELTA);
        } else if (patch.isFailed()) {
            send(subscriber, carrier, CacheUpdateEvent.EventType.ADD_ITEM, cacheId, key, newJson, requestId,
                    NearPatchOutcome.FULL_FALLBACK);
        } else {
            onOutcome.accept(NearPatchOutcome.SUPPRESSED);
        }
    }

    private void send(KeyFilteredConsumer subscriber, GatewayStreamUpdate carrier, CacheUpdateEvent.EventType eventType,
                      Reusable<?> cacheId, Reusable<?> key, Object value, RequestId requestId, NearPatchOutcome outcome) {
        carrier.set(cacheId, eventType, key, value, requestId);
        subscriber.accept(carrier);
        onOutcome.accept(outcome);
    }

    /** The String form of a cacheId/key for the String-facing near cache lookup; only reached on the patch (delta) path. */
    private static String text(Reusable<?> field) {
        if (field == null) {
            return null;
        }
        return field instanceof TextValue text ? text.asText() : String.valueOf(field.value());
    }
}
