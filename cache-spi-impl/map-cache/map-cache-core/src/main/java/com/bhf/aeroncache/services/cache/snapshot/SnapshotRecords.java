package com.bhf.aeroncache.services.cache.snapshot;

/**
 * Record framing for a cache manager's portion of a cluster snapshot. Each message is a single self-typed
 * record whose first field is a {@link #TYPE_LENGTH}-byte type discriminator. A manager writes, in order:
 * <pre>
 *   CACHE_BEGIN(cacheId, stats)          // once per cache, recreates it (even when empty)
 *   CACHE_ENTRY(key, value, hash) ...    // one per entry, loaded into the current cache
 *   ... (repeated per cache) ...
 *   MANAGER_END                          // marks the end of THIS manager's records
 * </pre>
 *
 * <p>{@link #MANAGER_END} lets each manager load exactly its own records and stop, since several managers
 * (regular caches, then counter caches) share one snapshot stream. Entries carry no cacheId and load into the
 * cache named by the most recent {@link #CACHE_BEGIN}; this is safe because a snapshot publication delivers
 * messages in order and each cache is written in full before the next.
 */
public final class SnapshotRecords {

    public static final int TYPE_LENGTH = Integer.BYTES;

    public static final int CACHE_BEGIN = 1;

    public static final int CACHE_ENTRY = 2;

    public static final int MANAGER_END = 3;

    private SnapshotRecords() {
    }
}
