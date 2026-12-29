package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.codecs.CacheTimersCodec;
import com.bhf.aeroncache.models.CompoundCacheKey;
import com.bhf.aeroncache.models.PendingRemove;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.services.CacheTimerService;
import com.bhf.aeroncache.services.cache.Cache;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.cluster.service.Cluster;
import io.aeron.logbuffer.FragmentHandler;
import lombok.extern.log4j.Log4j2;
import org.agrona.MutableDirectBuffer;
import org.agrona.collections.Long2ObjectHashMap;
import org.agrona.collections.MutableBoolean;
import org.agrona.collections.Object2ObjectHashMap;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Log4j2
public class CacheClusterTimerService<I extends Reusable,K extends Reusable,V extends Reusable> implements CacheTimerService<I,K> {

    static final int MAX_SPARES = 4096;

    private final Cluster cluster;
    private final Supplier<I> indexSupplier;
    private final Supplier<K> keySupplier;
    private final CacheTimersCodec<I, K> timersCodec;
    private final TimerCorrelationIdProvider timerCorrelationIdProvider;
    private final Long2ObjectHashMap<PendingRemove<I, K>> pendingRemoves = new Long2ObjectHashMap();
    // Each entry is keyed by its value's own cacheKey, so must be removed before the value is recycled.
    private final Map<CompoundCacheKey<I, K>, PendingRemove<I, K>> pendingRemoveByKey = new Object2ObjectHashMap<>();
    private final ArrayDeque<PendingRemove<I, K>> spares = new ArrayDeque<>();
    private final CompoundCacheKey<I, K> lookupKey;
    private final Consumer<TimerDetailsFlyweight<I,K>> removeConsumer;
    private final TimerDetailsFlyweight<I, K> timerDetailsFlyweight;

    public CacheClusterTimerService(Supplier<I> indexSupplier, Supplier<K> keySupplier, CacheTimersCodec<I,K> timersCodec, TimerCorrelationIdProvider timerCorrelationIdProvider,
                                    Cluster cluster, TimerDetailsFlyweight<I,K> timerDetailsFlyweight, Consumer<TimerDetailsFlyweight<I,K>> remove) {
        this.lookupKey = new CompoundCacheKey<>(indexSupplier.get(), keySupplier.get());
        this.indexSupplier = indexSupplier;
        this.keySupplier = keySupplier;
        this.cluster = cluster;
        this.removeConsumer = remove;
        this.timerDetailsFlyweight = timerDetailsFlyweight;
        this.timersCodec = timersCodec;
        this.timerCorrelationIdProvider = timerCorrelationIdProvider;
    }

    /**
     * Schedule the removal of an item from a cache.
     *
     * @param cacheId  The ID of the cache to remove from.
     * @param key      The key to remove.
     * @param cache    The cache to remove from.
     * @param deadline The epoch time at which to remove the item.
     */
    @Override
    public <CT extends Reusable> void scheduleItemRemoval(I cacheId, K key, Cache<I, K, CT> cache, long deadline) {
        lookupKey.clear();
        lookupKey.getCacheId().copyFrom(cacheId);
        lookupKey.getKey().copyFrom(key);

        var existing = pendingRemoveByKey.remove(lookupKey);
        if (existing != null) {
            long existingTimerId = existing.getTimerCorrelationId();
            boolean timerCancelled = cluster.cancelTimer(existingTimerId);
            var removedItem = pendingRemoves.remove(existingTimerId);
            log.info("Cancelled existing timer {} for key {} in cache {}, cancelled: {}, removed: {}", existingTimerId, key, cacheId, timerCancelled, removedItem);
            recycle(existing);
        }

        var timerCorrelationId = this.timerCorrelationIdProvider.getNextId();
        while(!cluster.scheduleTimer(timerCorrelationId, deadline)){

        }
        log.info("Scheduled timer for {} to remove key {} from cache {} correlationId {}", deadline, key, cacheId, timerCorrelationId);

        var pendingRemove = spares.pollLast();
        if (pendingRemove == null) {
            pendingRemove = new PendingRemove<>(0, indexSupplier.get(), keySupplier.get(), 0);
        }
        pendingRemove.set(timerCorrelationId, cacheId, key, deadline);
        pendingRemoves.put(timerCorrelationId, pendingRemove);
        pendingRemoveByKey.put(pendingRemove.getCacheKey(), pendingRemove);
    }

    /** Keep for reuse a pending remove that is no longer in either map. */
    private void recycle(PendingRemove<I, K> pendingRemove) {
        if (spares.size() < MAX_SPARES) {
            spares.addLast(pendingRemove);
        }
    }

    @Override
    public boolean cancelItemRemoval(I cacheId, K key) {
        lookupKey.clear();
        lookupKey.getCacheId().copyFrom(cacheId);
        lookupKey.getKey().copyFrom(key);

        var pendingRemove = pendingRemoveByKey.remove(lookupKey);

        if (pendingRemove != null) {
            long correlationId = pendingRemove.getTimerCorrelationId();
            while(!cluster.cancelTimer(correlationId)){

            }
            pendingRemoves.remove(correlationId);
            recycle(pendingRemove);
            return true;
        }

        return false;
    }

    @Override
    public int onTakeSnapshot(final ExclusivePublication snapshotPublication, MutableDirectBuffer timersBuffer) {
        log.info("Got request to take snapshot");

        var timersSize = pendingRemoves.keySet().size();

        timersBuffer.putInt(0, timersSize);

        log.info("Total timers to snapshot: {}", timersSize);
        int cumulativeLength = 4;
        if (timersSize > 0) {
            int timersSnapshotted = 0;
            for (var t : pendingRemoves.keySet().stream().sorted().toList()) {
                var pendingTimer = pendingRemoves.get(t);
                var correlationId = pendingTimer.getTimerCorrelationId();
                var key = pendingTimer.getKeyToRemove();
                var cacheId = pendingTimer.getCacheToRemoveOn();
                var deadline = pendingTimer.getDeadline();
                var codec = timersCodec;
                int length = codec.encodeCacheTimer(timersBuffer, cumulativeLength, correlationId, key, cacheId, deadline);
                cumulativeLength += length;
                timersSnapshotted++;
            }
        }
        return cumulativeLength;
    }

    @Override
    public void loadSnapshot(final Cluster cluster, final Image snapshotImage) {
        log.info("Got request to load snapshot");
        MutableBoolean timersSnapshotFinished = new MutableBoolean(false);

        FragmentHandler handler = (buffer, offset, length, header) -> {
            int timersSize = buffer.getInt(offset);

            log.info("Total timers to load: {}", timersSize);

            if (timersSize > 0) {
                var codec = timersCodec;
                codec.decodeCacheTimers(timersSize, pendingRemoves, buffer, offset + 4, cluster);
                log.info("Loaded {} timers", pendingRemoves.size());

                for (var x : pendingRemoves.values()) {
                    log.info("Timer on cache {} key {}, correlationId {}", x.getCacheToRemoveOn(), x.getKeyToRemove(), x.getTimerCorrelationId());
                    // Remove first: put alone would keep an equal key that belongs to another pending remove.
                    pendingRemoveByKey.remove(x.getCacheKey());
                    pendingRemoveByKey.put(x.getCacheKey(), x);
                }
            }

            timersSnapshotFinished.set(true);
        };

        while (!timersSnapshotFinished.get()) {
            snapshotImage.poll(handler, 1);
            if (timersSnapshotFinished.value) break;
        }
    }

    @Override
    public void onTimerEvent(final long correlationId, final long timestamp) {
        var pendingRemove = pendingRemoves.remove(correlationId);

        log.info("Timer event received for correlationId {} at timestamp {}, pendingRemove: {}", correlationId, timestamp, pendingRemove);

        if (pendingRemove != null) {
            I cache = pendingRemove.getCacheToRemoveOn();
            K key = pendingRemove.getKeyToRemove();

            lookupKey.clear();
            lookupKey.getCacheId().copyFrom(cache);
            lookupKey.getKey().copyFrom(key);
            var scheduled = pendingRemoveByKey.remove(lookupKey);

            if (scheduled != null) {
                timerDetailsFlyweight.setCache(cache);
                timerDetailsFlyweight.setKey(key);
                timerDetailsFlyweight.setCorrelationId(correlationId);
                removeConsumer.accept(timerDetailsFlyweight);
            }
            recycle(pendingRemove);
        }
        else{
            log.warn("No pending remove on timer event found for correlationId {}", correlationId);
        }
    }

    @Override
    public void forEachTimer(Consumer<PendingRemove<I, K>> consumer) {
        for (var pendingRemove : pendingRemoves.values()) {
            consumer.accept(pendingRemove);
        }
    }

}
