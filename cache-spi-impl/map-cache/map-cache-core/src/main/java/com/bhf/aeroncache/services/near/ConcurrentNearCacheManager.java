package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.patch.JsonMergePatch;
import lombok.extern.log4j.Log4j2;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Map-backed {@link NearCacheManager}. By default every store is a {@link ConcurrentHashMap}, since the near
 * cache is written by the egress thread while HTTP worker threads read and prime it. When the queued cache
 * client agent owns every near-cache access on its single thread, the {@code concurrent=false} variant backs
 * the stores with plain {@link HashMap}s, dropping the concurrency overhead.
 */
@Log4j2
public class ConcurrentNearCacheManager<V> implements NearCacheManager<V> {

    private final boolean concurrent;
    private final Map<String, NearCacheInstance<String, V>> nearCacheMap;

    public ConcurrentNearCacheManager() {
        this(true);
    }

    /**
     * @param concurrent {@code true} to back the cache stores with {@link ConcurrentHashMap}s (accessed from more
     *                   than one thread); {@code false} for plain {@link HashMap}s, valid only when a single thread
     *                   (the queued cache client agent) owns every access.
     */
    public ConcurrentNearCacheManager(boolean concurrent) {
        this.concurrent = concurrent;
        this.nearCacheMap = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
    }

    @Override
    public void put(String cacheId, String key, V value) {
        nearCacheMap.computeIfAbsent(cacheId, id -> new NearCacheInstance<>(id, concurrent)).put(key, value);
    }

    @Override
    public boolean contains(String cacheId) {
        return nearCacheMap.containsKey(cacheId);
    }

    @Override
    public void handleCacheUpdate(CacheUpdateEvent<V> cacheUpdateEvent) {
        handleCacheUpdate(cacheUpdateEvent.cacheId(), cacheUpdateEvent.eventType(),
                cacheUpdateEvent.itemKey(), cacheUpdateEvent.itemValue());
    }

    @Override
    public void handleCacheUpdate(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey, V itemValue) {

        switch(eventType){
            case ADD_ITEM -> put(cacheId, itemKey, itemValue);
            case PATCH_ITEM -> applyPatch(cacheId, itemKey, itemValue);
            case DELETE_CACHE -> nearCacheMap.remove(cacheId);
            case REMOVE_ITEM -> {
                // Resolve the instance once: a concurrent remove(cacheId) / DELETE_CACHE (e.g. an admin
                // stopNearCaching on another thread) must not turn a containsKey/get pair into a null deref.
                var instance = nearCacheMap.get(cacheId);
                if (instance != null) {
                    instance.remove(itemKey);
                }
            }
            case CLEAR_CACHE -> {
                var instance = nearCacheMap.get(cacheId);
                if (instance != null) {
                    instance.clear();
                }
            }
            default -> log.warn("Unknown update action: {} for cacheId {} key {}", eventType, cacheId, itemKey);
        }
    }

    /**
     * Apply a JSON merge patch delta onto the value already held locally, reconstructing the full value. A
     * downstream consumer that subscribed for patch updates receives a full {@code ADD_ITEM} baseline first
     * and {@code PATCH_ITEM} deltas thereafter, so by the time a patch arrives the key normally already holds
     * a value. If there is no prior JSON value to merge onto (no baseline yet, or a non-JSON value such as a
     * counter), the patch is treated as the whole value.
     *
     * @param cacheId the cache the update applies to.
     * @param itemKey the item key.
     * @param patch   the merge patch document (its value type carries a JSON string for regular caches).
     */
    @SuppressWarnings("unchecked")
    private void applyPatch(String cacheId, String itemKey, V patch) {
        var instance = nearCacheMap.computeIfAbsent(cacheId, id -> new NearCacheInstance<>(id, concurrent));
        // Merge atomically against whatever value is held for the key at apply time. A plain get-then-put
        // would let a concurrent put (e.g. an HTTP worker thread priming the key from the source cache) land
        // between the read of the baseline and the write of the merged result, losing that update or merging
        // the patch onto a stale baseline and leaving the near cache permanently diverged from the cluster.
        instance.compute(itemKey, (key, existing) -> {
            if (existing instanceof String existingJson && patch instanceof String patchJson) {
                return (V) JsonMergePatch.applyMergePatch(existingJson, patchJson);
            }
            return patch;
        });
    }

    @Override
    public NearCache<String, V> get(String cacheId) {
        return nearCacheMap.get(cacheId);
    }

    @Override
    public Set<String> cacheIds() {
        return Set.copyOf(nearCacheMap.keySet());
    }

    @Override
    public boolean remove(String cacheId) {
        return nearCacheMap.remove(cacheId) != null;
    }
}
