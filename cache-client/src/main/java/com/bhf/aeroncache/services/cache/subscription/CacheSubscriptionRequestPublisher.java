package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.near.NearCacheReprimer;

import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Transport-agnostic publisher that subscribes client sessions to cache update events and fans the
 * resulting stream out to the registered per-session consumers. It backs the WebSocket and SSE
 * gateways and the HTTP near cache; transport-specific teardown is layered on by thin subclasses that
 * translate their lifecycle callbacks into {@link #removeSession} / {@link #unsubscribeSession}.
 *
 * <p>A shared cluster session is subscribed only once per {@code (cacheId, key, mode)}; sessions
 * interested in the same cache share that subscription and each receives only the keys it asked for.
 */
@Log4j2
public class CacheSubscriptionRequestPublisher<I extends Reusable, K extends Reusable, V extends Reusable> extends ObservingCacheRequestPublisher<I,K,V, String, String, String> implements CacheSubscriptions, NearCacheReprimer, SubscriptionMetrics.Stats {

    private final Map<String, List<KeyFilteredConsumer>> cacheSubscriptions = new ConcurrentHashMap<>();
    private final Set<String> clusterSubscriptionKeys = ConcurrentHashMap.newKeySet();
    private final NearCacheManager<Object> nearCacheManager;
    private final String nearCacheSessionId;
    private final Set<String> nearWarmCaches = ConcurrentHashMap.newKeySet();
    private final NearCachePrimingTable primingTable = new NearCachePrimingTable();

    private final SubscriptionMetrics metrics = new SubscriptionMetrics();
    private final NearCachePatchEmitter patchEmitter;

    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher) {
        this(rbPublisher, null, null);
    }

    /**
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the near cache session id (required when {@code nearCacheManager} is non-null).
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             String nearCacheSessionId) {
        super(rbPublisher);
        this.nearCacheManager = nearCacheManager;
        this.nearCacheSessionId = nearCacheSessionId;
        this.patchEmitter = new NearCachePatchEmitter(nearCacheManager, metrics);
    }

    public boolean isNearCacheEnabled() {
        return nearCacheManager != null;
    }

    /** Whether every given cache holds a warm local copy. An empty list is not warm. */
    private boolean allCachesWarm(List<String> cacheIds) {
        return isNearCacheEnabled() && !cacheIds.isEmpty()
                && new LinkedHashSet<>(cacheIds).stream().allMatch(nearCacheManager::contains);
    }

    /**
     * Register this publisher's subscription gauges on a Micrometer registry. The internal near-cache session is
     * excluded from the counts, so they reflect client subscriptions only.
     *
     * @param domain the cache domain ({@code cache} or {@code counters}), attached as the {@code domain} tag.
     */
    public void registerMetrics(MeterRegistry registry, String domain) {
        metrics.register(registry, domain, isNearCacheEnabled(), this);
    }

    /** Client-session consumers, excluding the internal near-cache session. */
    private Stream<KeyFilteredConsumer> clientConsumers() {
        return cacheSubscriptions.values().stream()
                .flatMap(List::stream)
                .filter(c -> !Objects.equals(c.getId(), nearCacheSessionId));
    }

    @Override
    public double subscriptionCount(boolean keyed) {
        return clientConsumers().filter(c -> c.isKeyed() == keyed).count();
    }

    @Override
    public double nearSubscriberCount(boolean keyed) {
        return clientConsumers().filter(c -> c.isKeyed() == keyed).map(KeyFilteredConsumer::getId).distinct().count();
    }

    @Override
    public double patchSubscriberCount() {
        return clientConsumers().filter(KeyFilteredConsumer::generatesPatch).map(KeyFilteredConsumer::getId).distinct().count();
    }

    @Override
    public double subscriberSessionCount() {
        return clientConsumers().map(KeyFilteredConsumer::getId).distinct().count();
    }

    @Override
    public double warmNearCacheCount() {
        return nearWarmCaches.size();
    }

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    @Override
    public void subscribeToCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, List<String> cacheIds,
                                 String sessionId, String requestId, boolean sendSnapshot, Consumer<CacheUpdateEvent> consumer) {
        subscribeToCache(cluster, subscriptionFailureHandler, () -> {}, cacheIds, null, SubscriptionMode.FULL, sessionId, requestId, sendSnapshot, consumer);
    }

    /**
     * Subscribe a session to cache updates for specific keys and mode.
     *
     * @param cacheIds the caches to subscribe to (parallel to {@code keys}).
     * @param keys     the keys parallel to {@code cacheIds}; a {@code null} entry (or {@code null} list) means
     *                 a whole-cache subscription.
     * @param mode     {@link SubscriptionMode#FULL} or {@link SubscriptionMode#PATCH}.
     */
    @Override
    public void subscribeToCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                                 List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                                 String requestId, boolean sendSnapshot, Consumer<CacheUpdateEvent> consumer) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var nearEligible = isNearCacheEnabled() && sendSnapshot && !sessionId.equals(nearCacheSessionId);

        if (!nearEligible) {
            subscribeWithoutNearHydration(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys,
                    effectiveMode, sessionId, requestId, sendSnapshot, consumer);
            return;
        }

        // Hydrating, near-cache-eligible subscription. Only the first (cold) subscriber ever requests a cluster
        // snapshot; a second snapshot subscribe on the shared session returns DUPLICATE_SUBSCRIPTION with no
        // entries, so a concurrently cold subscriber must not issue one. Each cache is served on its priming state.
        var distinctCaches = new LinkedHashSet<>(cacheIds);
        if (keys == null && effectiveMode == SubscriptionMode.FULL) {
            subscribeWholeCacheFromNearCache(cluster, subscriptionFailureHandler, subscriptionAckHandler,
                    distinctCaches, sessionId, requestId, consumer);
        } else {
            subscribeKeyedOrPatchFromNearCache(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds,
                    keys, effectiveMode, distinctCaches, sessionId, requestId, sendSnapshot, consumer);
        }
    }

    /**
     * Serve a non-hydrating subscription (no snapshot requested) or any subscription when the near cache is off.
     * On an already-warm cache it rides the near cache session's whole-cache cluster subscription instead of
     * opening a redundant one: no snapshot, only live updates filtered to its keys (deltas for PATCH subscribers),
     * which is exactly what the cluster would send such a subscriber.
     */
    private void subscribeWithoutNearHydration(AeronCache cluster, Consumer<Void> subscriptionFailureHandler,
                                               Runnable subscriptionAckHandler, List<String> cacheIds, List<String> keys,
                                               SubscriptionMode mode, String sessionId, String requestId,
                                               boolean sendSnapshot, Consumer<CacheUpdateEvent> consumer) {
        var keyed = (keys != null);
        if (isNearCacheEnabled() && !sessionId.equals(nearCacheSessionId) && allCachesWarm(cacheIds)) {
            var generatePatch = (mode == SubscriptionMode.PATCH);
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode,
                    sessionId, requestId, false, false, generatePatch, consumer);
            new LinkedHashSet<>(cacheIds).forEach(c -> metrics.recordNearSubscriptionServed(keyed));
            return;
        }
        doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode,
                sessionId, requestId, true, sendSnapshot, false, consumer);
    }

    /**
     * Serve a hydrating key-based or PATCH subscription. It is servable locally only from a cache whose full copy
     * is ready; a cold or priming cache has no complete copy to replay the keys or a PATCH baseline from, so it
     * takes the plain cluster path - a different (cacheId, key, mode) than the whole-cache prime, so not a duplicate.
     */
    private void subscribeKeyedOrPatchFromNearCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler,
                                                    Runnable subscriptionAckHandler, List<String> cacheIds,
                                                    List<String> keys, SubscriptionMode mode, Set<String> distinctCaches,
                                                    String sessionId, String requestId, boolean sendSnapshot,
                                                    Consumer<CacheUpdateEvent> consumer) {
        var keyed = (keys != null);
        if (distinctCaches.stream().allMatch(primingTable::isReady)) {
            var generatePatch = (mode == SubscriptionMode.PATCH);
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode,
                    sessionId, requestId, false, false, generatePatch, consumer);
            var keysByCache = groupKeysByCache(cacheIds, keys);
            for (var cacheId : distinctCaches) {
                replayNearCache(cacheId, keysByCache.get(cacheId), requestId, consumer);
                metrics.recordNearHydrationServed(keyed);
            }
        } else {
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode,
                    sessionId, requestId, true, sendSnapshot, false, consumer);
        }
    }

    /**
     * Serve a hydrating whole-cache FULL subscription by classifying each cache as ready, priming or cold and
     * serving each on its own path. Discovering a priming cache and claiming a cold one are a single atomic
     * putIfAbsent, so among concurrent subscribers to a cold cache exactly one becomes its primer and the rest
     * defer behind that primer's snapshot.
     */
    private void subscribeWholeCacheFromNearCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler,
                                                  Runnable subscriptionAckHandler, Set<String> distinctCaches,
                                                  String sessionId, String requestId, Consumer<CacheUpdateEvent> consumer) {
        var readyCaches = new ArrayList<String>();
        var coldCaches = new ArrayList<String>();
        var deferredCaches = new ArrayList<String>();
        var deferredPrimes = new ArrayList<NearCachePrimingTable.Priming>();
        for (var cacheId : distinctCaches) {
            var classification = primingTable.classify(cacheId);
            switch (classification.state()) {
                case READY -> readyCaches.add(cacheId);
                case COLD -> coldCaches.add(cacheId);
                case PRIMING -> {
                    deferredCaches.add(cacheId);
                    deferredPrimes.add(classification.priming());
                }
            }
        }

        // A subscriber that primes a cold cache acks off that cluster subscribe's confirmation; otherwise the ack
        // fires as soon as the ridden subscriptions are registered. Either way the subscribe is acked exactly once.
        Runnable onceAck = runOnce(subscriptionAckHandler);
        Runnable rideAck = coldCaches.isEmpty() ? onceAck : () -> { };

        hydrateReadyCaches(cluster, subscriptionFailureHandler, rideAck, readyCaches, sessionId, requestId, consumer);
        deferPrimingCaches(cluster, subscriptionFailureHandler, rideAck, deferredCaches, deferredPrimes, sessionId, requestId, consumer);
        primeColdCaches(cluster, subscriptionFailureHandler, onceAck, coldCaches, sessionId, requestId, consumer);
    }

    /** Ready caches: ride the shared subscription and hydrate from the ready local copy now. */
    private void hydrateReadyCaches(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable ack,
                                    List<String> readyCaches, String sessionId, String requestId,
                                    Consumer<CacheUpdateEvent> consumer) {
        if (readyCaches.isEmpty()) {
            return;
        }
        doSubscribe(cluster, subscriptionFailureHandler, ack, readyCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, false, false, false, consumer);
        for (var cacheId : readyCaches) {
            replayNearCache(cacheId, null, requestId, consumer);
            metrics.recordNearHydrationServed(false);
        }
    }

    /**
     * Priming caches: ride for live updates now and queue a one-off hydration replay fired when the in-flight prime
     * completes. Check-and-enqueue is serialized with that completion on the priming monitor, so the subscriber is
     * either enqueued before the drain or sees the cache ready and replays now.
     */
    private void deferPrimingCaches(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable ack,
                                    List<String> deferredCaches, List<NearCachePrimingTable.Priming> deferredPrimes,
                                    String sessionId, String requestId, Consumer<CacheUpdateEvent> consumer) {
        if (deferredCaches.isEmpty()) {
            return;
        }
        doSubscribe(cluster, subscriptionFailureHandler, ack, deferredCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, false, false, false, consumer);
        for (int i = 0; i < deferredCaches.size(); i++) {
            var cacheId = deferredCaches.get(i);
            var deferred = new DeferredHydration(cacheId, requestId, consumer, subscriptionFailureHandler);
            if (primingTable.deferOrReplay(deferredPrimes.get(i), deferred)) {
                replayNearCache(cacheId, null, requestId, consumer);
                metrics.recordNearHydrationServed(false);
            }
        }
    }

    /**
     * Cold caches: this subscriber is their single primer. Hydrate it from the cluster snapshot while teeing it
     * into the near cache, pin the local copy with the internal session, and on end-of-batch flip each cache to
     * ready (replaying deferred subscribers) or roll the prime back if it did not succeed.
     */
    private void primeColdCaches(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable ack,
                                 List<String> coldCaches, String sessionId, String requestId,
                                 Consumer<CacheUpdateEvent> consumer) {
        if (coldCaches.isEmpty()) {
            return;
        }
        Consumer<CacheUpdateEvent> teeConsumer = event -> {
            nearCacheManager.handleCacheUpdate(event);
            consumer.accept(event);
        };
        Consumer<Boolean> onPrimeComplete = succeeded -> coldCaches.forEach(cacheId -> settlePrime(cacheId, succeeded));
        doSubscribe(cluster, subscriptionFailureHandler, ack, coldCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, true, true, false, teeConsumer, onPrimeComplete);
        for (var cacheId : coldCaches) {
            if (nearWarmCaches.add(cacheId)) {
                registerNearCacheSession(cluster, cacheId);
            }
        }
    }

    /**
     * Register the internal near cache session as a non-snapshot subscriber so the shared cluster subscription
     * and local copy survive client churn. The copy is warmed by the triggering client's teed snapshot, so this
     * never requests its own (which would be an entry-less DUPLICATE_SUBSCRIPTION).
     */
    private void registerNearCacheSession(AeronCache cluster, String cacheId) {
        log.info("Registering near cache session for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
                nearCacheSessionId, requestId, true, false, false, nearConsumer);
    }

    /**
     * Prime the near cache up front so the first hydrating subscription rides the warm copy instead of a cold
     * cluster snapshot. Unlike {@link #registerNearCacheSession}, this requests the snapshot itself since there
     * is no client to tee one from. A cache already warm is left untouched.
     *
     * @return true if priming started, false if already warm or the near cache is disabled.
     */
    public boolean primeNearCache(AeronCache cluster, String cacheId) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        if (!nearWarmCaches.add(cacheId)) {
            return false;
        }
        primingTable.startPriming(cacheId);
        log.info("Priming near cache for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
                nearCacheSessionId, requestId, true, true, false, nearConsumer,
                succeeded -> settlePrime(cacheId, succeeded));
        return true;
    }

    @Override
    public void clearNearCacheState() {
        if (nearCacheManager != null) {
            for (String cacheId : nearCacheManager.cacheIds()) {
                nearCacheManager.remove(cacheId);
            }
        }
        nearWarmCaches.clear();
        primingTable.clear();
        clusterSubscriptionKeys.clear();
        cacheSubscriptions.clear();
    }

    @Override
    public boolean reprimeNearCache(AeronCache cluster, String cacheId, Runnable onComplete) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        var alreadyWarm = !nearWarmCaches.add(cacheId);
        if (alreadyWarm) {
            onComplete.run();
            return true;
        }
        primingTable.startPriming(cacheId);
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
                nearCacheSessionId, requestId, true, true, false, nearConsumer,
                succeeded -> {
                    settlePrime(cacheId, succeeded);
                    onComplete.run();
                });
        return true;
    }

    /**
     * Apply a completed prime. On success the cache flips to ready and the deferred subscribers are hydrated from
     * the now-complete local copy. On failure the warm marker and local copy are dropped so the next subscriber
     * re-primes cleanly, and the deferred subscribers are failed so they can re-subscribe. Invoked from the
     * primer's snapshot end-of-batch, on the egress thread.
     */
    private void settlePrime(String cacheId, boolean succeeded) {
        if (succeeded) {
            primingTable.markReadyAndDrain(cacheId, this::replayDeferred);
        } else {
            primingTable.rollback(cacheId,
                    () -> {
                        nearWarmCaches.remove(cacheId);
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

    /** Hydrate one deferred subscriber from the now-ready local copy. */
    private void replayDeferred(DeferredHydration deferred) {
        replayNearCache(deferred.cacheId, null, deferred.requestId, deferred.consumer);
        metrics.recordNearHydrationServed(false);
    }

    /**
     * Replay a near-cached cache's current contents to a subscriber as {@code ADD_ITEM} events. A key-filtered
     * subscriber gets only its keys; a whole-cache subscriber (empty or {@code null} keys) gets every key.
     */
    private void replayNearCache(String cacheId, Set<String> keys, String requestId, Consumer<CacheUpdateEvent> consumer) {
        var nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        var allKeys = (keys == null || keys.isEmpty());
        nearCache.snapshot().forEach((key, value) -> {
            if (allKeys || keys.contains(key)) {
                consumer.accept(new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId));
            }
        });
    }

    /** Wrap a runnable so it runs at most once, to ack a subscribe exactly once across multiple per-cache paths. */
    private static Runnable runOnce(Runnable delegate) {
        var done = new AtomicBoolean(false);
        return () -> {
            if (done.compareAndSet(false, true)) {
                delegate.run();
            }
        };
    }

    /** The caches currently kept warm in the near cache. */
    public Set<String> warmNearCaches() {
        return Set.copyOf(nearWarmCaches);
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
     * Stop near caching a cache: drop the internal subscription (releasing the cluster subscription if no clients
     * remain) and the local copy. Active client subscriptions are unaffected.
     *
     * @return true if a local copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        nearWarmCaches.remove(cacheId);
        primingTable.remove(cacheId);
        var requestId = UUID.randomUUID().toString();
        unsubscribeSession(cluster, requestId, nearCacheSessionId, cacheId);
        return nearCacheManager != null && nearCacheManager.remove(cacheId);
    }

    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<CacheUpdateEvent> consumer) {
        doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode, sessionId,
                requestId, clusterSubscribe, sendSnapshot, generatePatch, consumer, succeeded -> {});
    }

    /**
     * Register the per-session consumers and, when {@code clusterSubscribe} is set, send the cluster subscribe
     * for any new {@code (cacheId, key, mode)} combinations. {@code onSnapshotComplete} fires once when the
     * hydration snapshot terminates: {@code true} if it fully landed, {@code false} if it did not (failed or
     * entry-less duplicate). When riding a warm cache nothing is sent to the cluster.
     */
    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<CacheUpdateEvent> consumer, Consumer<Boolean> onSnapshotComplete) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var keysByCache = groupKeysByCache(cacheIds, keys);

        var subscribeCacheIds = new ArrayList<String>();
        var subscribeKeys = new ArrayList<String>();
        var subscribeModes = new ArrayList<SubscriptionMode>();
        if (clusterSubscribe) {
            keysByCache.forEach((cacheId, keySet) -> {
                if (keySet.isEmpty()) {
                    var isNew = clusterSubscriptionKeys.add(clusterSubscriptionKey(cacheId, null, effectiveMode));
                    if (sendSnapshot || isNew) {
                        subscribeCacheIds.add(cacheId);
                        subscribeKeys.add(null);
                        subscribeModes.add(effectiveMode);
                    }
                } else {
                    for (var key : keySet) {
                        var isNew = clusterSubscriptionKeys.add(clusterSubscriptionKey(cacheId, key, effectiveMode));
                        if (sendSnapshot || isNew) {
                            subscribeCacheIds.add(cacheId);
                            subscribeKeys.add(key);
                            subscribeModes.add(effectiveMode);
                        }
                    }
                }
            });
        }

        var nothingSentToCluster = subscribeCacheIds.isEmpty();
        if (!nothingSentToCluster) {
            log.info("Sending request to cluster to subscribe to caches {}, keys {}, mode {}", subscribeCacheIds, subscribeKeys, effectiveMode);
            sendCacheSubscriptionRequest(cluster, requestId, subscribeCacheIds, subscribeKeys, subscribeModes, sendSnapshot, subscriptionFailureHandler, subscriptionAckHandler, consumer, onSnapshotComplete);
        }

        keysByCache.forEach((cacheId, keySet) -> {
            var currentSubscribers = cacheSubscriptions.computeIfAbsent(cacheId, x -> new CopyOnWriteArrayList<>());
            log.info("Adding subscription for cache {}, keys {}, send snapshot {} client session {}", cacheId, keySet, sendSnapshot, sessionId);
            currentSubscribers.add(new KeyFilteredConsumer(sessionId, keySet.isEmpty() ? null : new LinkedHashSet<>(keySet), generatePatch, consumer));
        });

        // With nothing sent to the cluster there is no confirmation to wait on, so the subscription is acked now
        // and its hydration (from a warm local copy, if any) is already complete.
        if (nothingSentToCluster) {
            subscriptionAckHandler.run();
            onSnapshotComplete.accept(true);
        }
    }

    /**
     * Group the requested keys per cache, in encounter order. An empty set denotes a whole-cache subscription;
     * a {@code null} key entry (or {@code null} list) contributes nothing, leaving that cache whole.
     */
    private static Map<String, Set<String>> groupKeysByCache(List<String> cacheIds, List<String> keys) {
        var keysByCache = new LinkedHashMap<String, Set<String>>();
        for (int i = 0; i < cacheIds.size(); i++) {
            var cacheId = cacheIds.get(i);
            var key = (keys == null) ? null : keys.get(i);
            var keySet = keysByCache.computeIfAbsent(cacheId, x -> new LinkedHashSet<>());
            if (key != null) {
                keySet.add(key);
            }
        }
        return keysByCache;
    }

    private void sendCacheSubscriptionRequest(AeronCache cluster, String requestId, List<String> cacheId, List<String> keys,
                                              List<SubscriptionMode> modes, boolean sendSnapshot,
                                              Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                                              Consumer<CacheUpdateEvent> streamingEventConsumer, Consumer<Boolean> onSnapshotComplete) {
        // The whole subscribe is one atomic cluster command, so the first confirmed result means every requested
        // subscription is live - ack once. The snapshot may arrive in several batches; fire onSnapshotComplete
        // once, on the terminal result (end-of-batch for success, or any non-success, which carries no more).
        var acked = new AtomicBoolean(false);
        var completed = new AtomicBoolean(false);
        sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, subscriptionResult -> {
            var status = subscriptionResult.getStatus();
            if (status != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't subscribe to cache {}, status={}", cacheId, status);
                if (status != CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                    log.warn("Calling subscription failure handler to close session");
                    subscriptionFailureHandler.accept(null);
                } else {
                    log.warn("Not calling subscription failure handler");
                }
            }

            if ((status == CacheOperationStatus.SUCCESS || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION)
                    && acked.compareAndSet(false, true)) {
                subscriptionAckHandler.run();
            }

            if (subscriptionResult.getEntries() != null && !subscriptionResult.getEntries().isEmpty()) {
                subscriptionResult.getEntries().forEach((entryKey, entryValue) -> {
                    var key = String.valueOf(entryKey.value());
                    streamingEventConsumer.accept(new CacheUpdateEvent(subscriptionResult.getCacheId().toString(),
                            CacheUpdateEvent.EventType.ADD_ITEM, key, entryValue.value(), requestId));
                });
            }

            var terminal = (status != CacheOperationStatus.SUCCESS) || subscriptionResult.isEob();
            if (terminal && completed.compareAndSet(false, true)) {
                // A successful end-of-batch means the snapshot fully landed; any other terminal status did not.
                onSnapshotComplete.accept(status == CacheOperationStatus.SUCCESS);
            }
        });
    }

    private void sendCacheUnsubscribeRequest(AeronCache cluster, String requestId, String cacheId) {
        sendCacheUnsubscribe(requestId, cacheId, unsubscribeResult -> {
            if (unsubscribeResult.getStatus() != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't unsubscribe from cache {}, request ID {}", cacheId, requestId);
            } else {
                var removedSubscriptions = cacheSubscriptions.remove(cacheId);
                if (removedSubscriptions != null) {
                    log.info("Removed {} subscriptions to cacheId {}", removedSubscriptions.size(), cacheId);
                }
                forgetClusterSubscriptions(cacheId);
            }
        });
    }

    /** Drop every cluster-subscription combination recorded for a cache. */
    private void forgetClusterSubscriptions(String cacheId) {
        clusterSubscriptionKeys.removeIf(k -> k.startsWith(cacheId + '\u0001'));
    }

    /**
     * Remove a client session's subscriptions across all caches, sending a cluster unsubscribe for any cache
     * left with no subscribers.
     */
    protected void removeSession(AeronCache cluster, String requestId, String sessionId) {
        cacheSubscriptions.forEach((cacheId, consumers) -> {
            var removed = consumers.removeIf(subscriber -> subscriber.getId().equals(sessionId));
            if (removed) {
                log.info("Removed session ID: {} subscription to cacheId: {}", sessionId, cacheId);
                if (consumers.isEmpty()) {
                    log.info("Removed last client subscription on cacheId: {}", cacheId);
                    sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
                    cacheSubscriptions.remove(cacheId);
                    forgetClusterSubscriptions(cacheId);
                }
            }
        });
    }

    /**
     * Remove one client session's subscription to one cache (explicit unsubscribe). If this was the last
     * subscriber, a cluster unsubscribe is sent.
     */
    public void unsubscribeSession(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        var consumers = cacheSubscriptions.get(cacheId);
        if (consumers == null) {
            return;
        }
        var removed = consumers.removeIf(subscriber -> subscriber.getId().equals(sessionId));
        if (removed && consumers.isEmpty()) {
            log.info("Removed last client subscription on cacheId: {} via explicit unsubscribe", cacheId);
            sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
            cacheSubscriptions.remove(cacheId);
            forgetClusterSubscriptions(cacheId);
        }
    }

    /**
     * Fan an event out to a cache's subscribers, skipping those whose key filter the (non-null) key misses and
     * swallowing per-subscriber failures. A {@code null} event from {@code eventFor} means the subscriber was
     * already served (see the near-cache patch path) and is skipped.
     */
    private void dispatch(Object cacheKey, String key, Function<KeyFilteredConsumer, CacheUpdateEvent> eventFor) {
        var subscribers = cacheSubscriptions.get(cacheKey);
        if (subscribers == null) {
            return;
        }
        subscribers.forEach(subscriber -> {
            if (key != null && !subscriber.matches(key)) {
                return;
            }
            try {
                var event = eventFor.apply(subscriber);
                if (event != null) {
                    subscriber.accept(event);
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> result) {
        // Drive any pending command response before dispatching the streaming event.
        super.handleCacheCleared(result);
        var cacheId = String.valueOf(result.getCacheId());
        dispatch(result.getCacheId().value(), null,
                c -> new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, result.getRequestId()));
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> result) {
        super.handleCacheDeleted(result);
        // A deleted cache is no longer warm; its near cache copy is dropped by handleCacheUpdate.
        nearWarmCaches.remove(String.valueOf(result.getCacheId().value()));
        primingTable.remove(String.valueOf(result.getCacheId().value()));
        var cacheId = String.valueOf(result.getCacheId());
        dispatch(result.getCacheId().value(), null,
                c -> new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.DELETE_CACHE, null, null, result.getRequestId()));
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> result) {
        super.handleCacheEntryRemoved(result);
        var cacheId = String.valueOf(result.getCacheId());
        var key = result.getKey().value().toString();
        dispatch(result.getCacheId().value(), key,
                c -> new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.REMOVE_ITEM, key, null, result.getRequestId()));
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> result) {
        var cacheId = String.valueOf(result.getCacheId());
        var fromClusterPatch = result.isPatch();
        var key = result.getKey().value().toString();
        var value = result.getValue().value();
        var requestId = result.getRequestId();
        var eventType = fromClusterPatch ? CacheUpdateEvent.EventType.PATCH_ITEM : CacheUpdateEvent.EventType.ADD_ITEM;

        // Capture the warm copy's pre-update value before the near cache session consumer overwrites it, so a
        // near-cache delta is computed old -> new. Only a full (non-cluster-patch) JSON string can be diffed.
        final String prevJson = patchEmitter.baseline(fromClusterPatch, cacheId, key, value);
        final String newJson = (value instanceof String s) ? s : null;

        dispatch(result.getCacheId().value(), key, subscriber -> {
            if (subscriber.generatesPatch() && !fromClusterPatch && newJson != null) {
                patchEmitter.emit(subscriber, cacheId, key, prevJson, newJson, requestId);
                return null;
            }
            return new CacheUpdateEvent(cacheId, eventType, key, value, requestId);
        });
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        super.handleCounterIncremented(result);
        dispatchCounterValue(result.getCacheId().value(), String.valueOf(result.getCacheId()),
                result.getKey().value().toString(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        super.handleCounterDecremented(result);
        dispatchCounterValue(result.getCacheId().value(), String.valueOf(result.getCacheId()),
                result.getKey().value().toString(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        super.handleCounterSet(result);
        dispatchCounterValue(result.getCacheId().value(), String.valueOf(result.getCacheId()),
                result.getKey().value().toString(), result.getCounterValue(), result.getRequestId());
    }

    /** Fan a counter value out to a cache's subscribers as an {@code ADD_ITEM} event. */
    private void dispatchCounterValue(Object cacheKey, String cacheId, String key, Object value, String requestId) {
        dispatch(cacheKey, key, c -> new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId));
    }
}
