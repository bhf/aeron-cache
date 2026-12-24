package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.cache.snapshot.CacheEntrySnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.CacheIdSnapshotCodec;
import com.bhf.aeroncache.services.cache.snapshot.SnapshotRecords;
import com.bhf.aeroncache.services.integrity.StreamingHasher;
import com.bhf.aeroncache.services.patch.ValuePatchProvider;
import com.bhf.aeroncache.utils.InPlaceSort;
import io.aeron.ExclusivePublication;
import io.aeron.cluster.service.Cluster;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A cache implementation backed by a Java {@link Map} implementation.
 *
 * @param <I> The type the cache is indexed on.
 * @param <K> The type of the key.
 * @param <V> The type of the value.
 */
@Log4j2
public class MapCache<I extends Reusable, K extends Reusable, V extends Reusable> extends AbstractCache<I, K, V>{

    final Map<K, V> cache;
    private final V emptyValue;
    private final CacheIdSnapshotCodec<I> cacheIdSnapshotCodec;
    private final MutableDirectBuffer buffer = new ExpandableArrayBuffer();
    private final CacheEntrySnapshotCodec<K, V> cacheEntrySnapshotCodec;
    private final ValuePatchProvider<I,K,V> patchProvider;
    private final StreamingHasher<String> contentHasher;

    /**
     * Reused across snapshots so taking a snapshot does not allocate a fresh backing array for the key
     * list each time. The list is filled from the backing map's (unsorted) key set and then sorted in
     * place with {@link InPlaceSort#heapSort}, which allocates nothing, rather than {@code List.sort},
     * whose TimSort allocates a temporary merge array for unsorted input. Only ever touched on the
     * agent thread.
     */
    private final ArrayList<K> sortedKeysScratch = new ArrayList<>();
    private final Comparator<K> keyComparator;

    public MapCache(Supplier<I> indexSupplier, Supplier<K> keySupplier, Supplier<V> valueSupplier,
                    Supplier<Map<K, V>> mapSupplier, CacheIdSnapshotCodec<I> cacheIdSnapshotCodec,
                    CacheEntrySnapshotCodec<K, V> cacheEntrySnapshotCodec, ValuePatchProvider<I, K, V> patchProvider,
                    StreamingHasher<String> contentHasher) {
        super(indexSupplier, keySupplier, valueSupplier);
        this.cache = mapSupplier.get();
        this.emptyValue = valueSupplier.get();
        this.cacheIdSnapshotCodec = cacheIdSnapshotCodec;
        this.cacheEntrySnapshotCodec = cacheEntrySnapshotCodec;
        this.keyComparator = cacheEntrySnapshotCodec.getKeyComparator();
        this.patchProvider = patchProvider;
        this.contentHasher = contentHasher;
    }

    @Override
    public AddCacheEntryResult<I, K> add(K key, V value) {
        addCacheEntryResult.clearReusableFields();
        addCacheEntryResult.getEntryKey().copyFrom(key);
        K newKey = keySupplier.get();
        newKey.copyFrom(key);
        V newValue = valueSupplier.get();
        newValue.copyFrom(value);
        cache.put(newKey, newValue);
        addCacheEntryResult.setEntryAdded(true);
        addCacheEntryResult.setStatus(CacheOperationStatus.SUCCESS);
        stats.addedCount++;
        stats.size = cache.size();
        recordMutation();
        return addCacheEntryResult;
    }

    @Override
    public AddCacheEntryResult<I, K> add(K key, V value, PatchValueResult<I, K, V> mergePatchOut) {
        V previousValue = mergePatchOut != null ? cache.get(key) : null;
        var result = add(key, value);
        if (mergePatchOut != null) {
            produceMergePatch(key, previousValue, value, mergePatchOut);
        }
        return result;
    }

    private void produceMergePatch(K key, V previousValue, V newValue, PatchValueResult<I, K, V> mergePatchOut) {
        patchProvider.produceMergePatch(key, previousValue, newValue, mergePatchOut);
    }

    @Override
    public GetCacheEntryResult<I, K, V> get(K key) {
        getCacheEntryResult.clearReusableFields();
        getCacheEntryResult.getEntryKey().copyFrom(key);

        if (cache.containsKey(key)) {
            getCacheEntryResult.getEntryValue().copyFrom(cache.get(key));
            getCacheEntryResult.setStatus(CacheOperationStatus.SUCCESS);
        } else {
            getCacheEntryResult.getEntryValue().copyFrom(emptyValue);
            getCacheEntryResult.setStatus(CacheOperationStatus.UNKNOWN_KEY);
        }

        return getCacheEntryResult;
    }

    @Override
    public PatchValueResult<I, K, V> patchValue(K key, V patch) {
        patchValueResult.clearReusableFields();
        patchValueResult.getEntryKey().copyFrom(key);

        if (!cache.containsKey(key)) {
            patchValueResult.setStatus(CacheOperationStatus.UNKNOWN_KEY);
            return patchValueResult;
        }

        V existingValue = cache.get(key);
        try {
            if (patchProvider.applyPatch(patch, existingValue)) {
                patchValueResult.getEntryValue().copyFrom(existingValue);
                patchValueResult.setStatus(CacheOperationStatus.SUCCESS);
                recordMutation();
            } else {
                patchValueResult.getEntryValue().copyFrom(existingValue);
                patchValueResult.setStatus(CacheOperationStatus.ERROR);
            }
        } catch (Exception e) {
            log.warn("Failed to patch value for key {}, reason: {}", key, e.getMessage());
            patchValueResult.getEntryValue().copyFrom(existingValue);
            patchValueResult.setStatus(CacheOperationStatus.ERROR);
        }

        return patchValueResult;
    }


    @Override
    public RemoveCacheEntryResult<I, K> remove(K key) {
        removeCacheEntryResult.clearReusableFields();
        removeCacheEntryResult.getKey().copyFrom(key);
        var removed = cache.remove(key);
        removeCacheEntryResult.setRemoved(removed != null);
        removeCacheEntryResult.setStatus(removed != null ?
                CacheOperationStatus.SUCCESS : CacheOperationStatus.UNKNOWN_KEY);
        stats.removedCount++;
        stats.size = cache.size();
        if (removed != null) {
            recordMutation();
        }
        return removeCacheEntryResult;
    }

    @Override
    public ClearCacheResult<I> clearEntries() {
        clearCacheResult.clearReusableFields();
        cache.clear();
        clearCacheResult.setStatus(CacheOperationStatus.SUCCESS);
        stats.clearedCount++;
        stats.size = 0;
        recordMutation();
        return clearCacheResult;
    }

    @Override
    public Map<K, V> getAllEntries() {
        return cache;
    }

    @Override
    protected long computeContentHash() {
        contentHasher.reset();
        for (var key : getSortedKeys()) {
            V value = cache.get(key);
            // Hash the textual form so this is correct whether keys/values are backed by a String or a
            // byte buffer; both (and ReusableLong) render their content via toString().
            contentHasher.addToHash(key.toString()).addToHash(value.toString());
        }
        return contentHasher.getHash();
    }

    @Override
    public void takeSnapshot(ExclusivePublication snapshotPublication, I cacheId, Cluster cluster) {
        offerCacheBegin(snapshotPublication, cacheId, cluster);

        var allEntries = getAllEntries();
        var sortedKeys = getSortedKeys();
        int entriesSnapshotted = 0;

        for (var key : sortedKeys) {
            ++entriesSnapshotted;
            var value = allEntries.get(key);
            offerCacheEntry(snapshotPublication, key, value, cluster);

            if (entriesSnapshotted % 100 == 0) {
                cluster.idleStrategy().idle();
            }
        }

        log.info("Snapshot for cache {} sent successfully with {} entries", cacheId, entriesSnapshotted);
    }

    private void offerCacheBegin(ExclusivePublication snapshotPublication, I cacheId, Cluster cluster) {
        int offset = SnapshotRecords.TYPE_LENGTH;
        offset = cacheIdSnapshotCodec.serializeCacheId(cacheId, buffer, offset);
        offset = stats.encode(buffer, offset);
        buffer.putInt(0, SnapshotRecords.CACHE_BEGIN);
        offerRecord(snapshotPublication, offset, cluster);
    }

    private void offerCacheEntry(ExclusivePublication snapshotPublication, K key, V value, Cluster cluster) {
        int offset = SnapshotRecords.TYPE_LENGTH;
        offset = cacheEntrySnapshotCodec.serializeCacheEntry(key, value, buffer, offset);
        buffer.putInt(0, SnapshotRecords.CACHE_ENTRY);
        offerRecord(snapshotPublication, offset, cluster);
    }

    private void offerRecord(ExclusivePublication snapshotPublication, int length, Cluster cluster) {
        while (snapshotPublication.offer(buffer, 0, length) < 0) {
            cluster.idleStrategy().idle();
        }
    }

    /**
     * Collect the cache keys into {@link #sortedKeysScratch} and sort them in place. The scratch list
     * and its comparator are reused across calls and the sort is an allocation-free in-place heapsort,
     * so taking a snapshot no longer allocates the key list's backing array nor a TimSort temporary
     * merge array. The returned list is the shared scratch instance, valid only until the next call.
     */
    private List<K> getSortedKeys() {
        sortedKeysScratch.clear();
        for (var key : cache.keySet()) {
            sortedKeysScratch.add(key);
        }
        InPlaceSort.heapSort(sortedKeysScratch, keyComparator);
        return sortedKeysScratch;
    }

    @Override
    public int applyStats(DirectBuffer buffer, int offset) {
        offset = stats.decode(buffer, offset);
        log.info("Loaded stats for cache Id: {}, size: {}, added: {}", stats.getCacheId(), stats.size, stats.addedCount);
        return offset;
    }

    @Override
    public int loadEntry(DirectBuffer buffer, int offset) {
        return cacheEntrySnapshotCodec.deserializeCacheEntry(buffer, offset, cache);
    }

}
