package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.DirectBuffer;
import org.agrona.collections.Object2ObjectHashMap;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * A single near cache keyed and buffer-backed by {@link ReusableBytes} rather than {@link String}, so the
 * hot point-read path ({@link #getView(DirectBuffer)}) can be served from a byte-view over the inbound request
 * frame without decoding the key to a String, and text values are returned to the caller as {@link ReusableBytes}
 * that the response encoder writes straight from their bytes.
 *
 * <p>String keys arrive only on the (cold/update) {@link NearCache} methods: those encode the key into a probe or
 * an owning key with no intermediate {@code byte[]} (via {@link ReusableBytes#copyFromUtf8}). Text values are stored
 * owning-copied into {@link ReusableBytes}; on the single-threaded fast path a repeated write to an existing key
 * mutates the held value buffer in place, so steady-state updates allocate nothing. Non-text values (such as counter
 * longs) are stored boxed as-is.</p>
 *
 * <p>When {@code concurrent} the store is a {@link ConcurrentHashMap} and every lookup allocates its own probe; the
 * in-place value reuse is dropped so a reader never observes a half-written value. The single-threaded gateway uses
 * the non-concurrent variant, which shares one probe and never allocates on a read or an existing-key update.</p>
 *
 * @param <V> the near cache value type (expected to be {@code Object}; text values are held as {@link ReusableBytes}).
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

    /**
     * Zero-copy point read: probe the store with a view over {@code keyView} and return the held value, or
     * {@link NearCacheManager#NEAR_CACHE_MISS} if the key is absent. The near cache never stores a {@code null}
     * value, so an absent mapping is reported as a miss rather than a held {@code null}.
     */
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

    /**
     * Store a full value under a key, both supplied as byte-views, copying their bytes straight into the held buffers
     * with no String round-trip - the fully zero-copy update path. The probe wraps the key view (no copy); on the
     * single-threaded path a rewrite of an existing byte-backed key reuses the held value buffer, so a steady-state
     * update allocates nothing. A new key allocates one owning key/value pair copied from the views.
     */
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
    public int size() {
        return localCache.size();
    }

    /**
     * Store {@code value} under {@code key}. A text value is buffer-backed into {@link ReusableBytes}: on the
     * single-threaded path a rewrite of an existing text key mutates the held buffer in place (no allocation, key
     * unchanged); otherwise a fresh owning key/value pair is inserted. Returns the stored object.
     */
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
            insert(key, stored);
            return stored;
        }

        // Non-text value (e.g. a counter long): stored boxed as-is, replacing any previous value.
        insert(key, value);
        return value;
    }

    private void insert(String key, Object value) {
        final ReusableBytes owningKey = new ReusableBytes();
        owningKey.copyFromUtf8(key);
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
