package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.collections.Object2ObjectHashMap;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * A single near cache keyed and buffer-backed by {@link ReusableBytes} rather than {@link String}.
 *
 * <p>Non-concurrent instances (the single-threaded gateway) share one probe and reuse a held text value's buffer
 * in place on an existing-key rewrite, so reads and steady-state updates allocate nothing. Concurrent instances
 * allocate a probe per call and never reuse in place, so a reader never sees a half-written value.</p>
 */
@SuppressWarnings("unchecked")
public class BytesKeyedNearCacheInstance<V> implements NearCache<String, V> {

    private final boolean concurrent;
    private final Map<ReusableBytes, Object> localCache;
    private final ReusableBytes sharedProbe = new ReusableBytes();

    public BytesKeyedNearCacheInstance(boolean concurrent) {
        this.concurrent = concurrent;
        this.localCache = concurrent ? new ConcurrentHashMap<>() : new Object2ObjectHashMap<>();
    }

    /** Zero-copy point read: probe with a view over {@code keyView}; absent keys report {@code NEAR_CACHE_MISS}, never null. */
    public Object getView(DirectBuffer keyView) {
        final ReusableBytes probe = probe();
        probe.wrap(keyView, 0, keyView.capacity());
        final Object value = localCache.get(probe);
        return value == null ? NearCacheManager.NEAR_CACHE_MISS : value;
    }

    @Override
    public boolean containsKey(String key) {
        final ReusableBytes probe = probe();
        probe.copyFromUtf8(key);
        return localCache.containsKey(probe);
    }

    @Override
    public V get(String key) {
        final ReusableBytes probe = probe();
        probe.copyFromUtf8(key);
        return (V) localCache.get(probe);
    }

    @Override
    public void put(String key, V value) {
        store(key, value);
    }

    /** Zero-copy store from key/value views; on the single-threaded path a rewrite reuses the held value buffer. */
    public void putValueView(DirectBuffer keyView, DirectBuffer valueView) {
        final ReusableBytes probe = probe();
        probe.wrap(keyView, 0, keyView.capacity());
        final Object existing = localCache.get(probe);
        if (!concurrent && existing instanceof ReusableBytes held) {
            held.copyFrom(valueView, 0, valueView.capacity());
            return;
        }
        final ReusableBytes storedKey = new ReusableBytes();
        storedKey.copyFrom(keyView, 0, keyView.capacity());
        final ReusableBytes storedValue = new ReusableBytes();
        storedValue.copyFrom(valueView, 0, valueView.capacity());
        localCache.put(storedKey, storedValue);
    }

    @Override
    public V compute(String key, BiFunction<String, V, V> remappingFunction) {
        final ReusableBytes probe = probe();
        probe.copyFromUtf8(key);
        final V existing = (V) localCache.get(probe);
        final V newValue = remappingFunction.apply(key, existing);
        if (newValue == null) {
            localCache.remove(probe);
            return null;
        }
        return (V) store(key, newValue);
    }

    @Override
    public void remove(String key) {
        final ReusableBytes probe = probe();
        probe.copyFromUtf8(key);
        localCache.remove(probe);
    }

    @Override
    public void clear() {
        localCache.clear();
    }

    @Override
    public Map<String, V> snapshot() {
        final Map<String, V> copy = new LinkedHashMap<>(localCache.size());
        for (final Map.Entry<ReusableBytes, Object> entry : localCache.entrySet()) {
            copy.put(entry.getKey().asString(), (V) entry.getValue());
        }
        return copy;
    }

    @Override
    public void forEachHeld(BiConsumer<Object, Object> visitor) {
        localCache.forEach(visitor);
    }

    @Override
    public Object getHeld(Object key) {
        final Object value = key instanceof ReusableBytes bytes ? localCache.get(bytes) : get((String) key);
        return value == null ? NearCacheManager.NEAR_CACHE_MISS : value;
    }

    @Override
    public int size() {
        return localCache.size();
    }

    private Object store(String key, Object value) {
        final ReusableBytes probe = probe();
        probe.copyFromUtf8(key);
        final Object existing = localCache.get(probe);

        if (value instanceof String text) {
            if (!concurrent && existing instanceof ReusableBytes held) {
                held.copyFromUtf8(text);
                return held;
            }
            final ReusableBytes stored = new ReusableBytes();
            stored.copyFromUtf8(text);
            insert(probe, existing != null, stored);
            return stored;
        }

        insert(probe, existing != null, value);
        return value;
    }

    /** Store under the probe itself where it can't end up as a shared key: it is this call's own, or an equal key is held. */
    private void insert(ReusableBytes probe, boolean held, Object value) {
        if (concurrent || held) {
            localCache.put(probe, value);
            return;
        }
        final ReusableBytes owningKey = new ReusableBytes();
        owningKey.copyFrom(probe);
        localCache.put(owningKey, value);
    }

    private ReusableBytes probe() {
        if (concurrent) {
            return new ReusableBytes();
        }
        sharedProbe.clear();
        return sharedProbe;
    }
}
