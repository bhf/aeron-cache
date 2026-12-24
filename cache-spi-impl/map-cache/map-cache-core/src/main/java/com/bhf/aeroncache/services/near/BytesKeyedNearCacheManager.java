package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.patch.JsonMergePatch;
import com.bhf.aeroncache.types.ReusableBytes;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.collections.Object2ObjectHashMap;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link NearCacheManager} that keys its caches, and backs their keys/values, by bytes rather than String. It is
 * the near-cache counterpart of the gateway's byte-keyed observer store: the hot point read
 * ({@link #getPointRead(DirectBuffer, DirectBuffer)}) resolves the cache and key from byte-views over the inbound
 * request frame and hands back the held value as a {@link ReusableBytes}, so the gateway serves a near-cache hit and
 * encodes its response without decoding cacheId/key or re-encoding the value through a String.
 *
 * <p>The String-facing manager methods (used on the cold update/admin/whole-cache paths) encode the id into a probe
 * with no intermediate {@code byte[]} ({@link ReusableBytes#copyFromUtf8}); only inserting a previously unseen cache
 * allocates an owning key. Non-concurrent instances (the single-threaded gateway) share one cache-id probe; concurrent
 * instances allocate per call. Per-key/value storage is handled by {@link BytesKeyedNearCacheInstance}.</p>
 *
 * @param <V> the near cache value type (expected to be {@code Object}; text values are held as {@link ReusableBytes}).
 */
@Log4j2
@SuppressWarnings("unchecked")
public class BytesKeyedNearCacheManager<V> implements NearCacheManager<V> {

    private final boolean concurrent;
    private final Map<ReusableBytes, BytesKeyedNearCacheInstance<V>> nearCacheMap;
    private final ReusableBytes sharedCacheProbe = new ReusableBytes();

    public BytesKeyedNearCacheManager(boolean concurrent) {
        this.concurrent = concurrent;
        this.nearCacheMap = concurrent ? new ConcurrentHashMap<>() : new Object2ObjectHashMap<>();
    }

    @Override
    public void put(String cacheId, String key, V value) {
        getOrCreate(cacheId).put(key, value);
    }

    @Override
    public void putValueView(String cacheId, DirectBuffer keyView, DirectBuffer valueView) {
        getOrCreate(cacheId).putValueView(keyView, valueView);
    }

    @Override
    public void putValueView(DirectBuffer cacheIdView, DirectBuffer keyView, DirectBuffer valueView) {
        getOrCreate(cacheIdView).putValueView(keyView, valueView);
    }

    @Override
    public boolean contains(String cacheId) {
        return nearCacheMap.containsKey(cacheProbe(cacheId));
    }

    @Override
    public NearCache<String, V> get(String cacheId) {
        return nearCacheMap.get(cacheProbe(cacheId));
    }

    @Override
    public Object getPointRead(DirectBuffer cacheIdView, DirectBuffer keyView) {
        final ReusableBytes probe = cacheProbe();
        probe.wrap(cacheIdView, 0, cacheIdView.capacity());
        final BytesKeyedNearCacheInstance<V> instance = nearCacheMap.get(probe);
        if (instance == null) {
            return NEAR_CACHE_MISS;
        }
        return instance.getView(keyView);
    }

    @Override
    public void handleCacheUpdate(CacheUpdateEvent<V> cacheUpdateEvent) {
        handleCacheUpdate(cacheUpdateEvent.cacheId(), cacheUpdateEvent.eventType(),
                cacheUpdateEvent.itemKey(), cacheUpdateEvent.itemValue());
    }

    @Override
    public void handleCacheUpdate(String cacheId, CacheUpdateEvent.EventType eventType, String itemKey, V itemValue) {
        switch (eventType) {
            case ADD_ITEM -> put(cacheId, itemKey, itemValue);
            case PATCH_ITEM -> applyPatch(cacheId, itemKey, itemValue);
            case DELETE_CACHE -> remove(cacheId);
            case REMOVE_ITEM -> {
                final var instance = get(cacheId);
                if (instance != null) {
                    instance.remove(itemKey);
                }
            }
            case CLEAR_CACHE -> {
                final var instance = get(cacheId);
                if (instance != null) {
                    instance.clear();
                }
            }
            default -> log.warn("Unknown update action: {} for cacheId {} key {}", eventType, cacheId, itemKey);
        }
    }

    /**
     * Apply a JSON merge patch delta onto the value already held locally, reconstructing the full value. Mirrors
     * {@link ConcurrentNearCacheManager}, but the held value is a {@link ReusableBytes}, so it is materialised to a
     * String (on this cold update path) to feed the merge; the merged result is stored buffer-backed again. With no
     * prior JSON value (no baseline, or a non-text value) the patch is treated as the whole value.
     */
    private void applyPatch(String cacheId, String itemKey, V patch) {
        getOrCreate(cacheId).compute(itemKey, (key, existing) -> {
            final String existingJson = asJson(existing);
            if (existingJson != null && patch instanceof String patchJson) {
                return (V) JsonMergePatch.applyMergePatch(existingJson, patchJson);
            }
            return patch;
        });
    }

    private static String asJson(Object value) {
        if (value instanceof ReusableBytes bytes) {
            return bytes.asString();
        }
        return value instanceof String s ? s : null;
    }

    @Override
    public Set<String> cacheIds() {
        final Set<String> ids = new HashSet<>(nearCacheMap.size());
        for (final ReusableBytes key : nearCacheMap.keySet()) {
            ids.add(key.asString());
        }
        return Set.copyOf(ids);
    }

    @Override
    public boolean remove(String cacheId) {
        return nearCacheMap.remove(cacheProbe(cacheId)) != null;
    }

    private BytesKeyedNearCacheInstance<V> getOrCreate(String cacheId) {
        BytesKeyedNearCacheInstance<V> instance = nearCacheMap.get(cacheProbe(cacheId));
        if (instance == null) {
            final ReusableBytes owningKey = new ReusableBytes();
            owningKey.copyFromUtf8(cacheId);
            instance = new BytesKeyedNearCacheInstance<>(concurrent);
            nearCacheMap.put(owningKey, instance);
        }
        return instance;
    }

    /** As {@link #getOrCreate(String)} but probing by a cacheId byte-view, so the hot write path never decodes it. */
    private BytesKeyedNearCacheInstance<V> getOrCreate(DirectBuffer cacheIdView) {
        final ReusableBytes probe = cacheProbe();
        probe.wrap(cacheIdView, 0, cacheIdView.capacity());
        BytesKeyedNearCacheInstance<V> instance = nearCacheMap.get(probe);
        if (instance == null) {
            final ReusableBytes owningKey = new ReusableBytes();
            owningKey.copyFrom(cacheIdView, 0, cacheIdView.capacity());
            instance = new BytesKeyedNearCacheInstance<>(concurrent);
            nearCacheMap.put(owningKey, instance);
        }
        return instance;
    }

    private ReusableBytes cacheProbe(String cacheId) {
        final ReusableBytes probe = cacheProbe();
        probe.copyFromUtf8(cacheId);
        return probe;
    }

    private ReusableBytes cacheProbe() {
        if (concurrent) {
            return new ReusableBytes();
        }
        sharedCacheProbe.clear();
        return sharedCacheProbe;
    }
}
