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
     * A byte-keyed, buffer-backed near cache manager for zero-copy point reads off the inbound frame. Defaults to the
     * String-keyed {@link #createNearCacheManager(boolean)} for factories without a byte-keyed variant.
     */
    default <V> NearCacheManager<V> createBytesKeyedNearCacheManager(boolean concurrent) {
        return createNearCacheManager(concurrent);
    }
}
