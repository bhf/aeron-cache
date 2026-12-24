package com.bhf.aeroncache.near;

public interface NearCacheManagerFactory {

    /**
     * Create a new, empty near cache manager holding values of type {@code V}, safe for access from more than
     * one thread.
     *
     * @param <V> the near cache value type (for example {@code Object}).
     * @return a fresh {@link NearCacheManager}.
     */
    default <V> NearCacheManager<V> createNearCacheManager() {
        return createNearCacheManager(true);
    }

    /**
     * Create a new, empty near cache manager holding values of type {@code V}.
     *
     * @param concurrent {@code true} for a manager safe to access from more than one thread; {@code false} for a
     *                   single-threaded manager (valid only when one thread, such as the queued cache client
     *                   agent, owns every access), which drops the concurrency overhead.
     * @param <V>        the near cache value type (for example {@code Object}).
     * @return a fresh {@link NearCacheManager}.
     */
    <V> NearCacheManager<V> createNearCacheManager(boolean concurrent);

    /**
     * Create a new, empty near cache manager that keys and buffer-backs its entries by bytes, so a single-threaded
     * caller (such as the Aeron gateway agent) can serve point reads from byte-views over the inbound frame without
     * materialising cacheId/key/value as Strings.
     *
     * <p>Defaults to {@link #createNearCacheManager(boolean)} so factories without a byte-keyed variant stay on the
     * String-keyed manager; the map-cache implementation overrides it.
     *
     * @param concurrent {@code true} for a manager safe to access from more than one thread; {@code false} for a
     *                   single-threaded manager, which drops the concurrency overhead and pools its lookup keys.
     * @param <V>        the near cache value type (for example {@code Object}).
     * @return a fresh byte-keyed {@link NearCacheManager}, or the String-keyed manager if unsupported.
     */
    default <V> NearCacheManager<V> createBytesKeyedNearCacheManager(boolean concurrent) {
        return createNearCacheManager(concurrent);
    }
}
