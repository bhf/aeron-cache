package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.AgentTaskRunner;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.types.ReusableBytes;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Owns the near-cache lifecycle for a {@link CacheSubscriptionRequestPublisher}: which caches are kept warm, their
 * priming state, priming/re-priming/stopping, and replaying a warm local copy to hydrating subscribers.
 *
 * <p>The cluster subscriptions that keep a local copy warm are still registered through the owning publisher (via
 * {@link InternalSubscriptions}) so they share its {@code (cacheId, key, mode)} de-duplication and fan-out; this
 * type only decides when the internal near cache session subscribes, unsubscribes or is reset.</p>
 */
@Log4j2
public final class NearCacheCoordinator implements NearCacheReprimer {

    /** The subscription operations the coordinator drives on its owning publisher. */
    interface InternalSubscriptions {

        /**
         * Subscribe a session to a whole cache (FULL mode) at the cluster.
         *
         * @param onSnapshotComplete fired once when the hydration snapshot terminates: {@code true} if it fully
         *                           landed, {@code false} otherwise.
         */
        void subscribe(AeronCache cluster, String sessionId, String cacheId, boolean sendSnapshot,
                       Consumer<StreamingUpdate> consumer, Consumer<Boolean> onSnapshotComplete);

        /** Remove a session's subscription to a cache, releasing the cluster subscription if it was the last. */
        void unsubscribe(AeronCache cluster, String sessionId, String cacheId);

        /** Drop all cluster/client subscription bookkeeping, without any cluster I/O. */
        void clear();
    }

    /** How many entries a single replay chunk emits before yielding the agent thread, when running on it. */
    static final int REPLAY_CHUNK = 256;

    private final NearCacheManager<Object> nearCacheManager;
    private final String sessionId;
    private final InternalSubscriptions subscriptions;
    private final SubscriptionMetrics metrics;

    /**
     * When set (queued cache client agent), a large hydration replay is split into bounded chunks re-submitted to
     * the agent thread so it cannot head-of-line-block live dispatch or response decoding. When {@code null}, replay
     * runs to completion inline (the historical behaviour, used when replay is not on the single agent thread).
     */
    @Setter
    private AgentTaskRunner taskRunner;
    /** Replays with chunks still to run, by identity. Only used with a {@link #taskRunner}, so only on its thread. */
    private final List<Replay> unfinishedReplays = new ArrayList<>();
    private final Set<String> warmCaches;
    private final NearCachePrimingTable primingTable;
    private final NearCachePatchEmitter patchEmitter;

    /**
     * Warm-cache count maintained on each change to {@link #warmCaches} and sampled by the warm-caches gauge on the
     * Prometheus scrape thread, so that thread never iterates the (possibly non-concurrent) warm set directly.
     */
    private volatile int warmCount;

    /**
     * @param nearCacheManager the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param sessionId        the internal near cache session id (required when {@code nearCacheManager} is non-null).
     * @param concurrent       {@code true} to back the warm set and priming table with concurrent structures;
     *                         {@code false} for plain structures, valid only when a single thread (the queued cache
     *                         client agent) owns every near-cache access.
     */
    NearCacheCoordinator(NearCacheManager<Object> nearCacheManager, String sessionId,
                         InternalSubscriptions subscriptions, SubscriptionMetrics metrics, boolean concurrent) {
        this.nearCacheManager = nearCacheManager;
        this.sessionId = sessionId;
        this.subscriptions = subscriptions;
        this.metrics = metrics;
        this.warmCaches = concurrent ? ConcurrentHashMap.newKeySet() : new HashSet<>();
        this.primingTable = new NearCachePrimingTable(concurrent);
        this.patchEmitter = new NearCachePatchEmitter(nearCacheManager, metrics);
    }

    @Override
    public boolean isNearCacheEnabled() {
        return nearCacheManager != null;
    }

    /** The caches currently kept warm in the near cache. */
    @Override
    public Set<String> warmNearCaches() {
        return Set.copyOf(warmCaches);
    }

    /** The number of items held locally for a cache, or 0 if it is not warm. */
    public int nearCacheItemCount(String cacheId) {
        if (nearCacheManager == null) {
            return 0;
        }
        var nearCache = nearCacheManager.get(cacheId);
        return nearCache == null ? 0 : nearCache.size();
    }

    /**
     * Prime the near cache up front so the first hydrating subscription rides the warm copy instead of a cold
     * cluster snapshot. Unlike {@link #pinPrimedCaches}, this requests the snapshot itself since there is no
     * client to tee one from. A cache already warm is left untouched.
     *
     * @return true if priming started, false if already warm or the near cache is disabled.
     */
    public boolean primeNearCache(AeronCache cluster, String cacheId) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        if (!warmCaches.add(cacheId)) {
            return false;
        }
        refreshWarmCount();
        primingTable.startPriming(cacheId);
        log.info("Priming near cache for cacheId {}", cacheId);
        subscriptions.subscribe(cluster, sessionId, cacheId, true, nearCacheConsumer(),
                succeeded -> settlePrime(cacheId, succeeded));
        return true;
    }

    @Override
    public boolean reprimeNearCache(AeronCache cluster, String cacheId, Runnable onComplete) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        var alreadyWarm = !warmCaches.add(cacheId);
        if (alreadyWarm) {
            onComplete.run();
            return true;
        }
        refreshWarmCount();
        primingTable.startPriming(cacheId);
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        subscriptions.subscribe(cluster, sessionId, cacheId, true, nearCacheConsumer(),
                succeeded -> {
                    settlePrime(cacheId, succeeded);
                    onComplete.run();
                });
        return true;
    }

    /**
     * Stop near caching a cache: drop the internal subscription (releasing the cluster subscription if no clients
     * remain) and the local copy. Active client subscriptions are unaffected, so any still being hydrated from the
     * local copy get the rest of it first.
     *
     * @return true if a local copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        finishReplays(cacheId);
        warmCaches.remove(cacheId);
        refreshWarmCount();
        primingTable.remove(cacheId);
        subscriptions.unsubscribe(cluster, sessionId, cacheId);
        return nearCacheManager != null && nearCacheManager.remove(cacheId);
    }

    @Override
    public void clearNearCacheState() {
        if (nearCacheManager != null) {
            for (String cacheId : nearCacheManager.cacheIds()) {
                nearCacheManager.remove(cacheId);
            }
        }
        unfinishedReplays.clear();
        warmCaches.clear();
        refreshWarmCount();
        primingTable.clear();
        subscriptions.clear();
    }

    /** Whether a session is the internal near cache session. */
    boolean isInternalSession(String candidateSessionId) {
        return Objects.equals(candidateSessionId, sessionId);
    }

    int warmCacheCount() {
        return warmCount;
    }

    /** Republish the warm-cache count snapshot after mutating {@link #warmCaches}, on the mutating thread. */
    private void refreshWarmCount() {
        warmCount = warmCaches.size();
    }

    /** Whether every given cache holds a warm local copy. An empty list is not warm. */
    boolean allWarm(List<String> cacheIds) {
        return isNearCacheEnabled() && !cacheIds.isEmpty()
                && new LinkedHashSet<>(cacheIds).stream().allMatch(nearCacheManager::contains);
    }

    /** Whether a cache's prime has completed, so a hydrating subscriber can be served the whole local copy. */
    boolean isReady(String cacheId) {
        return primingTable.isReady(cacheId);
    }

    /** Classify a cache as ready, priming or cold, atomically claiming a cold one for the caller to prime. */
    NearCachePrimingTable.Classification classify(String cacheId) {
        return primingTable.classify(cacheId);
    }

    /**
     * Queue a subscriber behind an in-flight prime, or hydrate it now if the prime has already completed.
     * Check-and-enqueue is serialized with the prime's completion, so it is either drained or replayed here.
     */
    void deferOrReplay(NearCachePrimingTable.Priming priming, DeferredHydration deferred) {
        if (primingTable.deferOrReplay(priming, deferred)) {
            replayDeferred(deferred);
        }
    }

    /** A consumer that writes each update into the near cache before passing it on, to warm it from a client's snapshot. */
    Consumer<StreamingUpdate> tee(Consumer<StreamingUpdate> consumer) {
        return update -> {
            writeToNearCache(update);
            consumer.accept(update);
        };
    }

    /**
     * Mark caches a client is priming as warm and register the internal near cache session as a non-snapshot
     * subscriber, so the shared cluster subscription and local copy survive client churn. The copy is warmed by
     * the triggering client's teed snapshot, so this never requests its own (which would send the whole cache twice).
     */
    void pinPrimedCaches(AeronCache cluster, List<String> cacheIds) {
        for (var cacheId : cacheIds) {
            if (warmCaches.add(cacheId)) {
                refreshWarmCount();
                log.info("Registering near cache session for cacheId {}", cacheId);
                subscriptions.subscribe(cluster, sessionId, cacheId, false, nearCacheConsumer(), succeeded -> {});
            }
        }
    }

    /**
     * Apply a completed prime. On success the cache flips to ready and the deferred subscribers are hydrated from
     * the now-complete local copy. On failure the warm marker and local copy are dropped so the next subscriber
     * re-primes cleanly, and the deferred subscribers are failed so they can re-subscribe. Invoked from the
     * primer's snapshot end-of-batch, on the egress thread.
     */
    void settlePrime(String cacheId, boolean succeeded) {
        if (succeeded) {
            primingTable.markReadyAndDrain(cacheId, this::replayDeferred);
        } else {
            primingTable.rollback(cacheId,
                    () -> {
                        warmCaches.remove(cacheId);
                        refreshWarmCount();
                        if (nearCacheManager != null) {
                            nearCacheManager.remove(cacheId);
                        }
                    },
                    deferred -> {
                        if (deferred.failureHandler != null) {
                            deferred.failureHandler.accept(null);
                        }
                    });
        }
    }

    /**
     * A deleted cache is no longer warm; its local copy is dropped by the near cache session's update stream. The
     * session stays subscribed, so the copy can't go stale if the cache is re-created while clients still feed it.
     */
    void onCacheDeleted(String cacheId) {
        warmCaches.remove(cacheId);
        refreshWarmCount();
        primingTable.remove(cacheId);
    }

    /**
     * Replay a near-cached cache's current contents to a subscriber as {@code ADD_ITEM} events. A key-filtered
     * subscriber gets only its keys; a whole-cache subscriber (empty or {@code null} keys) gets every key.
     *
     * <p>With a {@link #taskRunner}, only the first chunk is replayed before this returns. The rest are submitted to it
     * one at a time, so that a large cache can't monopolise the thread.
     */
    void replay(String cacheId, Set<String> keys, String requestId, Consumer<StreamingUpdate> consumer) {
        var nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        var replayKeys = new ArrayList<>(keys == null || keys.isEmpty() ? nearCache.size() : keys.size());
        if (keys == null || keys.isEmpty()) {
            nearCache.forEachHeld((key, value) -> replayKeys.add(key));
        } else {
            replayKeys.addAll(keys);
        }
        var replay = new Replay(cacheId, replayKeys, requestId, consumer);
        if (taskRunner == null) {
            replay.emit(replayKeys.size());
        } else if (replay.emit(REPLAY_CHUNK)) {
            unfinishedReplays.add(replay);
            taskRunner.submit(() -> continueReplay(replay));
        }
    }

    /** Run a replay's next chunk, unless it was finished or dropped while the chunk was queued. */
    private void continueReplay(Replay replay) {
        if (unfinishedReplays.remove(replay) && replay.emit(REPLAY_CHUNK)) {
            unfinishedReplays.add(replay);
            taskRunner.submit(() -> continueReplay(replay));
        }
    }

    /** Emit all that is left of a cache's replays. */
    private void finishReplays(String cacheId) {
        unfinishedReplays.removeIf(replay -> {
            if (!replay.cacheId.equals(cacheId)) {
                return false;
            }
            try {
                replay.emit(Integer.MAX_VALUE);
            } catch (Exception e) {
                log.warn("Error hydrating a subscriber for cacheId {}", cacheId, e);
            }
            return true;
        });
    }

    /**
     * One subscriber's replay of a cache. Live updates may reach the subscriber between chunks, so only the keys are
     * listed up front. Each entry is read as it is emitted, and skipped if it has gone, so that a replay never undoes
     * an update the subscriber already has. Entries added since are not replayed, as the subscriber got them live.
     */
    private final class Replay {

        private final String cacheId;
        private final List<Object> keys;
        private final String requestId;
        private final Consumer<StreamingUpdate> consumer;
        private int next;

        private Replay(String cacheId, List<Object> keys, String requestId, Consumer<StreamingUpdate> consumer) {
            this.cacheId = cacheId;
            this.keys = keys;
            this.requestId = requestId;
            this.consumer = consumer;
        }

        /**
         * Emit the entries for up to {@code limit} more keys.
         *
         * @return whether any are left.
         */
        private boolean emit(int limit) {
            var nearCache = nearCacheManager.get(cacheId);
            if (nearCache == null) {
                return false;
            }
            int end = next + Math.min(limit, keys.size() - next);
            var update = new StreamingUpdate();
            while (next < end) {
                var key = keys.get(next++);
                var value = nearCache.getHeld(key);
                if (value != NearCacheManager.NEAR_CACHE_MISS) {
                    consumer.accept(update.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId));
                }
            }
            return next < keys.size();
        }
    }

    NearCachePatchEmitter patchEmitter() {
        return patchEmitter;
    }

    /** Hydrate one deferred subscriber from the now-ready local copy. */
    private void replayDeferred(DeferredHydration deferred) {
        replay(deferred.cacheId, null, deferred.requestId, deferred.consumer);
        metrics.recordNearHydrationServed(false);
    }

    private Consumer<StreamingUpdate> nearCacheConsumer() {
        return this::writeToNearCache;
    }

    private void writeToNearCache(StreamingUpdate update) {
        if (update.eventType() == CacheUpdateEvent.EventType.ADD_ITEM
                && update.rawItemKey() instanceof ReusableBytes key && update.rawItemValue() instanceof ReusableBytes value) {
            nearCacheManager.putValueView(update.cacheId(), key.value(), value.value());
        } else {
            nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.itemKey(), update.itemValue());
        }
    }
}
