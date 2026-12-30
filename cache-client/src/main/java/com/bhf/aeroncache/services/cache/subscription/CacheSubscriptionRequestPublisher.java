package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.CacheResponseBytesMapObservers;
import com.bhf.aeroncache.services.cache.impl.CacheResponseMapObservers;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Transport-agnostic publisher that subscribes client sessions to cache update events and fans the
 * resulting stream out to the registered per-session consumers. It backs the WebSocket and SSE
 * gateways and the HTTP near cache; transport-specific teardown is layered on by thin subclasses that
 * translate their lifecycle callbacks into {@link #removeSession} / {@link #unsubscribeSession}.
 *
 * <p>A shared cluster session is subscribed only once per {@code (cacheId, key, mode)}; sessions
 * interested in the same cache share that subscription and each receives only the keys it asked for.
 *
 * <p>The near cache lifecycle (warm set, priming, re-priming, stopping) is owned by the
 * {@link NearCacheCoordinator} exposed via {@link #nearCache()}; this class decides how each subscription is
 * served (from the warm local copy, behind an in-flight prime, or from the cluster).
 */
@Log4j2
public class CacheSubscriptionRequestPublisher<I extends Reusable, K extends Reusable, V extends Reusable> extends ObservingCacheRequestPublisher<I,K,V, String, String, String> implements CacheSubscriptions, SubscriptionMetrics.Stats {

    private final Map<String, List<KeyFilteredConsumer>> cacheSubscriptions;
    /** The id of each cache in {@link #cacheSubscriptions} by its bytes, to look it up from a result decoded to bytes. */
    private final Map<ReusableBytes, String> cacheIdsByBytes;
    private final Set<String> clusterSubscriptionKeys;
    private final boolean concurrent;

    private final SubscriptionMetrics metrics = new SubscriptionMetrics();
    private final NearCacheCoordinator nearCache;

    // Fan-out flyweights, reset per mutation and reused across its subscribers so one mutation is serialized once
    // rather than once per subscriber. Confined to the single egress/dispatch thread (the near cache's single-writer
    // invariant), so they need no synchronization; neither escapes a subscriber's synchronous accept. The full
    // update is shared by every full-mode subscriber (memoizing its encoding); the patch flyweight is reset per
    // PATCH subscriber (whose delta is unique), kept separate so it never clobbers the shared full update when the
    // two kinds interleave in a cache's subscriber list. Per-session hydration/replay uses its own.
    private final StreamingUpdate dispatchUpdate = new StreamingUpdate();
    private final StreamingUpdate patchUpdate = new StreamingUpdate();
    private final ReusableLong dispatchCounter = new ReusableLong();

    // Behind the gauges, which the Prometheus scrape thread samples. It must not iterate the subscription maps, which
    // the queued agent mutates with no concurrency guard.
    private final SubscriberCounts subscriberCounts = new SubscriberCounts();

    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher) {
        this(rbPublisher, null, null, true);
    }

    /**
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the near cache session id (required when {@code nearCacheManager} is non-null).
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             String nearCacheSessionId) {
        this(rbPublisher, nearCacheManager, nearCacheSessionId, true);
    }

    /**
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the near cache session id (required when {@code nearCacheManager} is non-null).
     * @param concurrent         {@code true} to back the subscription maps, observer stores and near cache with
     *                           concurrent structures (registration and resolution on different threads); {@code
     *                           false} for plain structures, valid only when a single thread (the queued cache
     *                           client agent) owns registration, resolution and every near-cache access.
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             String nearCacheSessionId, boolean concurrent) {
        this(rbPublisher, nearCacheManager, nearCacheSessionId, concurrent, new CacheResponseMapObservers<>(concurrent));
    }

    /**
     * @param observers matches each response to its request. Use {@link CacheResponseBytesMapObservers} for responses
     *                  decoded to bytes, so that it needs no String for the request id.
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             String nearCacheSessionId, boolean concurrent,
                                             CacheResponseMapObservers<I, K, V, String, String, String> observers) {
        super(rbPublisher, observers);
        this.concurrent = concurrent;
        this.cacheSubscriptions = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
        this.cacheIdsByBytes = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
        this.clusterSubscriptionKeys = concurrent ? ConcurrentHashMap.newKeySet() : new HashSet<>();
        this.nearCache = new NearCacheCoordinator(nearCacheManager, nearCacheSessionId,
                new NearCacheSubscriptions(), metrics, concurrent);
    }

    /** The near cache coordinator: warm cache listing, priming, stopping and reconnect re-priming. */
    public NearCacheCoordinator nearCache() {
        return nearCache;
    }

    /**
     * Register this publisher's subscription gauges on a Micrometer registry. The internal near-cache session is
     * excluded from the counts, so they reflect client subscriptions only.
     *
     * @param domain the cache domain ({@code cache} or {@code counters}), attached as the {@code domain} tag.
     */
    public void registerMetrics(MeterRegistry registry, String domain) {
        metrics.register(registry, domain, nearCache.isNearCacheEnabled(), this);
    }

    @Override
    public double subscriptionCount(boolean keyed) {
        return keyed ? subscriberCounts.keyedSubscriptions() : subscriberCounts.wholeSubscriptions();
    }

    @Override
    public double nearSubscriberCount(boolean keyed) {
        return keyed ? subscriberCounts.keyedSessions() : subscriberCounts.wholeSessions();
    }

    @Override
    public double patchSubscriberCount() {
        return subscriberCounts.patchSessions();
    }

    @Override
    public double subscriberSessionCount() {
        return subscriberCounts.sessions();
    }

    @Override
    public double warmNearCacheCount() {
        return nearCache.warmCacheCount();
    }

    /** Count an added subscriber, unless it is the near cache's own. Runs atomically with the add. */
    private void countAdded(KeyFilteredConsumer subscriber) {
        if (!nearCache.isInternalSession(subscriber.getId())) {
            subscriberCounts.add(subscriber.getId(), subscriber.isKeyed(), subscriber.generatesPatch());
        }
    }

    /** Discount a removed subscriber, unless it is the near cache's own. Runs atomically with the removal. */
    private void countRemoved(KeyFilteredConsumer subscriber) {
        if (!nearCache.isInternalSession(subscriber.getId())) {
            subscriberCounts.remove(subscriber.getId(), subscriber.isKeyed(), subscriber.generatesPatch());
        }
    }

    /** Remove a session's subscribers from a cache's list. */
    private boolean removeSessionFrom(List<KeyFilteredConsumer> subscribers, String sessionId) {
        return subscribers.removeIf(subscriber -> {
            if (!subscriber.getId().equals(sessionId)) {
                return false;
            }
            countRemoved(subscriber);
            return true;
        });
    }

    private static boolean hasSession(List<KeyFilteredConsumer> subscribers, String sessionId) {
        for (var subscriber : subscribers) {
            if (subscriber.getId().equals(sessionId)) {
                return true;
            }
        }
        return false;
    }

    /** A new per-cache subscriber list, concurrent only when registration and dispatch may run on different threads. */
    private List<KeyFilteredConsumer> newSubscriberList() {
        return concurrent ? new CopyOnWriteArrayList<>() : new ArrayList<>();
    }

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    @Override
    public void subscribeToCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, List<String> cacheIds,
                                 String sessionId, String requestId, boolean sendSnapshot, Consumer<StreamingUpdate> consumer) {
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
                                 String requestId, boolean sendSnapshot, Consumer<StreamingUpdate> consumer) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var nearEligible = nearCache.isNearCacheEnabled() && sendSnapshot && !nearCache.isInternalSession(sessionId);

        if (!nearEligible) {
            subscribeWithoutNearHydration(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys,
                    effectiveMode, sessionId, requestId, sendSnapshot, consumer);
            return;
        }

        // Hydrating, near-cache-eligible subscription. Only the first (cold) subscriber ever requests a cluster
        // snapshot; a second one would have the cluster send the whole cache again, so a concurrently cold
        // subscriber must not issue one. Each cache is served on its priming state.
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
                                               boolean sendSnapshot, Consumer<StreamingUpdate> consumer) {
        var keyed = (keys != null);
        if (nearCache.isNearCacheEnabled() && !nearCache.isInternalSession(sessionId) && nearCache.allWarm(cacheIds)) {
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
                                                    Consumer<StreamingUpdate> consumer) {
        var keyed = (keys != null);
        if (distinctCaches.stream().allMatch(nearCache::isReady)) {
            var generatePatch = (mode == SubscriptionMode.PATCH);
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode,
                    sessionId, requestId, false, false, generatePatch, consumer);
            var keysByCache = groupKeysByCache(cacheIds, keys);
            for (var cacheId : distinctCaches) {
                nearCache.replay(cacheId, keysByCache.get(cacheId), requestId, consumer);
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
                                                  String sessionId, String requestId, Consumer<StreamingUpdate> consumer) {
        var readyCaches = new ArrayList<String>();
        var coldCaches = new ArrayList<String>();
        var deferredCaches = new ArrayList<String>();
        var deferredPrimes = new ArrayList<NearCachePrimingTable.Priming>();
        for (var cacheId : distinctCaches) {
            var classification = nearCache.classify(cacheId);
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
                                    Consumer<StreamingUpdate> consumer) {
        if (readyCaches.isEmpty()) {
            return;
        }
        doSubscribe(cluster, subscriptionFailureHandler, ack, readyCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, false, false, false, consumer);
        for (var cacheId : readyCaches) {
            nearCache.replay(cacheId, null, requestId, consumer);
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
                                    String sessionId, String requestId, Consumer<StreamingUpdate> consumer) {
        if (deferredCaches.isEmpty()) {
            return;
        }
        doSubscribe(cluster, subscriptionFailureHandler, ack, deferredCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, false, false, false, consumer);
        for (int i = 0; i < deferredCaches.size(); i++) {
            var cacheId = deferredCaches.get(i);
            var deferred = new DeferredHydration(cacheId, requestId, consumer, subscriptionFailureHandler);
            nearCache.deferOrReplay(deferredPrimes.get(i), deferred);
        }
    }

    /**
     * Cold caches: this subscriber is their single primer. Hydrate it from the cluster snapshot while teeing it
     * into the near cache, pin the local copy with the internal session, and on end-of-batch flip each cache to
     * ready (replaying deferred subscribers) or roll the prime back if it did not succeed.
     */
    private void primeColdCaches(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable ack,
                                 List<String> coldCaches, String sessionId, String requestId,
                                 Consumer<StreamingUpdate> consumer) {
        if (coldCaches.isEmpty()) {
            return;
        }
        Consumer<Boolean> onPrimeComplete = succeeded -> coldCaches.forEach(cacheId -> nearCache.settlePrime(cacheId, succeeded));
        doSubscribe(cluster, subscriptionFailureHandler, ack, coldCaches, null, SubscriptionMode.FULL,
                sessionId, requestId, true, true, false, nearCache.tee(consumer), onPrimeComplete);
        nearCache.pinPrimedCaches(cluster, coldCaches);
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

    /** The subscription operations the {@link NearCacheCoordinator} drives for the internal near cache session. */
    private final class NearCacheSubscriptions implements NearCacheCoordinator.InternalSubscriptions {

        @Override
        public void subscribe(AeronCache cluster, String sessionId, String cacheId, boolean sendSnapshot,
                              Consumer<StreamingUpdate> consumer, Consumer<Boolean> onSnapshotComplete) {
            var requestId = UUID.randomUUID().toString();
            doSubscribe(cluster, v -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
                    sessionId, requestId, true, sendSnapshot, false, consumer, onSnapshotComplete);
        }

        @Override
        public void unsubscribe(AeronCache cluster, String sessionId, String cacheId) {
            unsubscribeSession(cluster, UUID.randomUUID().toString(), sessionId, cacheId);
        }

        @Override
        public void clear() {
            clusterSubscriptionKeys.clear();
            for (var cacheId : new ArrayList<>(cacheSubscriptions.keySet())) {
                cacheSubscriptions.computeIfPresent(cacheId, (id, subscribers) -> {
                    subscribers.forEach(CacheSubscriptionRequestPublisher.this::countRemoved);
                    cacheIdsByBytes.remove(ReusableBytes.build(id));
                    return null;
                });
            }
        }
    }

    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<StreamingUpdate> consumer) {
        doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode, sessionId,
                requestId, clusterSubscribe, sendSnapshot, generatePatch, consumer, succeeded -> {});
    }

    /**
     * Register the per-session consumers and, when {@code clusterSubscribe} is set, send the cluster subscribe
     * for any new {@code (cacheId, key, mode)} combinations. {@code onSnapshotComplete} fires once when the
     * hydration snapshot terminates: {@code true} if it fully landed, {@code false} if the subscribe failed. When
     * riding a warm cache nothing is sent to the cluster.
     *
     * <p>Each cache's subscriber is added, and its cluster subscriptions claimed, atomically with last-subscriber
     * removal on the same cache (see {@link #removeSubscriber}), so a new subscriber is never added to a list being
     * dropped, and its cluster subscriptions are never forgotten as it claims them.
     */
    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<StreamingUpdate> consumer, Consumer<Boolean> onSnapshotComplete) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var subscribeCacheIds = new ArrayList<String>();
        var subscribeKeys = new ArrayList<String>();
        var subscribeModes = new ArrayList<SubscriptionMode>();

        groupKeysByCache(cacheIds, keys).forEach((cacheId, keySet) -> {
            log.info("Adding subscription for cache {}, keys {}, send snapshot {} client session {}", cacheId, keySet, sendSnapshot, sessionId);
            var subscriber = new KeyFilteredConsumer(sessionId, keySet.isEmpty() ? null : keySet, generatePatch, consumer);
            cacheSubscriptions.compute(cacheId, (id, subscribers) -> {
                var current = subscribers;
                if (current == null) {
                    current = newSubscriberList();
                    cacheIdsByBytes.put(ReusableBytes.build(id), id);
                }
                if (clusterSubscribe) {
                    var keysOrWholeCache = keySet.isEmpty() ? Collections.<String>singleton(null) : keySet;
                    for (var key : keysOrWholeCache) {
                        var isNew = clusterSubscriptionKeys.add(clusterSubscriptionKey(id, key, effectiveMode));
                        if (sendSnapshot || isNew) {
                            subscribeCacheIds.add(id);
                            subscribeKeys.add(key);
                            subscribeModes.add(effectiveMode);
                        }
                    }
                }
                // The near cache session outlives a deleted cache, so it may already be here when the cache is re-primed.
                if (!nearCache.isInternalSession(sessionId) || !hasSession(current, sessionId)) {
                    current.add(subscriber);
                    countAdded(subscriber);
                }
                return current;
            });
        });

        // With nothing sent to the cluster there is no confirmation to wait on, so the subscription is acked now
        // and its hydration (from a warm local copy, if any) is already complete.
        if (subscribeCacheIds.isEmpty()) {
            subscriptionAckHandler.run();
            onSnapshotComplete.accept(true);
            return;
        }
        log.info("Sending request to cluster to subscribe to caches {}, keys {}, mode {}", subscribeCacheIds, subscribeKeys, effectiveMode);
        sendCacheSubscriptionRequest(cluster, requestId, subscribeCacheIds, subscribeKeys, subscribeModes, sendSnapshot, subscriptionFailureHandler, subscriptionAckHandler, consumer, onSnapshotComplete);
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
                                              Consumer<StreamingUpdate> streamingEventConsumer, Consumer<Boolean> onSnapshotComplete) {
        // The whole subscribe is one atomic cluster command, so the first confirmed result means every requested
        // subscription is live - ack once. The snapshot may arrive in several batches; fire onSnapshotComplete
        // once, on the terminal result (end-of-batch, or a failure, which carries no more). A duplicate is as good
        // as a success: the cluster session was already subscribed, and the cluster still sends the whole snapshot.
        var acked = new AtomicBoolean(false);
        var completed = new AtomicBoolean(false);
        sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, subscriptionResult -> {
            var status = subscriptionResult.getStatus();
            var confirmed = status == CacheOperationStatus.SUCCESS || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION;
            if (!confirmed) {
                log.warn("Couldn't subscribe to cache {}, status={}; calling subscription failure handler to close session",
                        cacheId, status);
                subscriptionFailureHandler.accept(null);
            } else if (status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                log.info("Already subscribed to cache {}", cacheId);
            }

            if (confirmed && acked.compareAndSet(false, true)) {
                subscriptionAckHandler.run();
            }

            if (subscriptionResult.getEntries() != null && !subscriptionResult.getEntries().isEmpty()) {
                var snapshotUpdate = new StreamingUpdate();
                var snapshotCacheId = text(subscriptionResult.getCacheId());
                subscriptionResult.getEntries().forEach((entryKey, entryValue) ->
                        streamingEventConsumer.accept(snapshotUpdate.set(snapshotCacheId,
                                CacheUpdateEvent.EventType.ADD_ITEM, entryKey, entryValue, requestId)));
            }

            var terminal = !confirmed || subscriptionResult.isEob();
            if (terminal && completed.compareAndSet(false, true)) {
                onSnapshotComplete.accept(confirmed);
            }
        });
    }

    /**
     * Send the cluster unsubscribe for a cache whose last local subscriber has gone. Local state is already
     * removed synchronously by the caller, so the confirmation only logs: touching state here would wipe a
     * subscriber that re-registered the cache while the unsubscribe was in flight.
     */
    private void sendCacheUnsubscribeRequest(AeronCache cluster, String requestId, String cacheId) {
        sendCacheUnsubscribe(requestId, cacheId, unsubscribeResult -> {
            if (unsubscribeResult.getStatus() != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't unsubscribe from cache {}, request ID {}", cacheId, requestId);
            }
        });
    }

    /** Drop every cluster-subscription combination recorded for a cache. */
    private void forgetClusterSubscriptions(String cacheId) {
        var prefix = cacheId + '\u0001';
        clusterSubscriptionKeys.removeIf(k -> k.startsWith(prefix));
    }

    /**
     * Remove a client session's subscriptions across all caches, sending a cluster unsubscribe for any cache
     * left with no subscribers.
     */
    protected void removeSession(AeronCache cluster, String requestId, String sessionId) {
        // Iterate a snapshot of the cache ids: removeSubscriber can drop a cache's entry (last subscriber gone),
        // which would be a concurrent structural modification of the non-concurrent map used on the queued agent.
        for (var cacheId : new ArrayList<>(cacheSubscriptions.keySet())) {
            removeSubscriber(cluster, requestId, sessionId, cacheId);
        }
    }

    /**
     * Remove one client session's subscription to one cache (explicit unsubscribe). If this was the last
     * subscriber, a cluster unsubscribe is sent.
     */
    public void unsubscribeSession(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        removeSubscriber(cluster, requestId, sessionId, cacheId);
    }

    /**
     * Remove a session's subscriber from a cache. Removing the last one drops the cache, forgets its cluster
     * subscriptions and sends the cluster unsubscribe, all atomically with {@link #doSubscribe} on the same cache.
     * A concurrent subscriber is therefore either added first (so the cache stays), or added afterwards with a
     * fresh cluster subscribe that goes out after this unsubscribe.
     */
    private void removeSubscriber(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        cacheSubscriptions.computeIfPresent(cacheId, (id, subscribers) -> {
            if (!removeSessionFrom(subscribers, sessionId)) {
                return subscribers;
            }
            log.info("Removed session ID: {} subscription to cacheId: {}", sessionId, id);
            if (!subscribers.isEmpty()) {
                return subscribers;
            }
            log.info("Removed last client subscription on cacheId: {}", id);
            cacheIdsByBytes.remove(ReusableBytes.build(id));
            forgetClusterSubscriptions(id);
            sendCacheUnsubscribeRequest(cluster, requestId, id);
            return null;
        });
    }

    private static String text(Reusable<?> field) {
        return field instanceof TextValue text ? text.asText() : String.valueOf(field.value());
    }

    /** The text of a result's cache id if it has any subscribers, or {@code null} if not. */
    private String subscribedCacheId(Reusable<?> cacheId) {
        return cacheId instanceof ReusableBytes bytes ? cacheIdsByBytes.get(bytes) : text(cacheId);
    }

    /**
     * Fan one identical update out to a cache's subscribers, skipping those whose key filter the (non-null) key
     * misses and swallowing per-subscriber failures. The update is set on the shared {@link #dispatchUpdate}
     * flyweight on the first matching subscriber and reused for the rest, so it is serialized once across them.
     *
     * <p>If the operation failed, only the near cache session gets the update: the cluster doesn't have the key or
     * cache, so the local copy shouldn't either, but nothing changed for clients.
     */
    private void dispatchShared(CacheOperationStatus status, Reusable<?> resultCacheId, Reusable<?> key,
                                CacheUpdateEvent.EventType eventType, Object value, RequestId requestId) {
        var cacheId = subscribedCacheId(resultCacheId);
        var subscribers = cacheId == null ? null : cacheSubscriptions.get(cacheId);
        if (subscribers == null) {
            return;
        }
        var update = dispatchUpdate;
        boolean set = false;
        for (var subscriber : subscribers) {
            if (key != null && !subscriber.matches(key)) {
                continue;
            }
            if (status != CacheOperationStatus.SUCCESS && !nearCache.isInternalSession(subscriber.getId())) {
                continue;
            }
            if (!set) {
                update.set(cacheId, eventType, key, value, requestId);
                set = true;
            }
            try {
                subscriber.accept(update);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> result) {
        // Drive any pending command response before dispatching the streaming event.
        super.handleCacheCleared(result);
        dispatchShared(result.getStatus(), result.getCacheId(), null, CacheUpdateEvent.EventType.CLEAR_CACHE,
                null, result.requestId());
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> result) {
        super.handleCacheDeleted(result);
        nearCache.onCacheDeleted(text(result.getCacheId()));
        dispatchShared(result.getStatus(), result.getCacheId(), null, CacheUpdateEvent.EventType.DELETE_CACHE,
                null, result.requestId());
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> result) {
        super.handleCacheEntryRemoved(result);
        dispatchShared(result.getStatus(), result.getCacheId(), result.getKey(), CacheUpdateEvent.EventType.REMOVE_ITEM,
                null, result.requestId());
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> result) {
        var cacheId = subscribedCacheId(result.getCacheId());
        var subscribers = cacheId == null ? null : cacheSubscriptions.get(cacheId);
        if (subscribers == null) {
            return;
        }
        var fromClusterPatch = result.isPatch();
        Reusable<?> key = result.getKey();
        Reusable<?> value = result.getValue();
        var requestId = result.requestId();
        var eventType = fromClusterPatch ? CacheUpdateEvent.EventType.PATCH_ITEM : CacheUpdateEvent.EventType.ADD_ITEM;

        // Capture the warm copy's pre-update value before the near cache session consumer overwrites it, so a
        // near-cache delta is computed old -> new. Only a full (non-cluster-patch) JSON string can be diffed.
        var patchEmitter = nearCache.patchEmitter();
        final String newJson = !fromClusterPatch && anyGeneratesPatch(subscribers) ? NearCachePatchEmitter.json(value) : null;
        final String prevJson = newJson == null ? null : patchEmitter.baseline(cacheId, text(key));

        // Full-mode subscribers all get the one shared update (serialized once); PATCH subscribers get a per-
        // subscriber delta on a separate flyweight, so interleaving the two kinds never discards the shared
        // update's memoized encoding.
        var fullUpdate = dispatchUpdate;
        boolean fullSet = false;
        for (var subscriber : subscribers) {
            if (!subscriber.matches(key)) {
                continue;
            }
            try {
                if (subscriber.generatesPatch() && newJson != null) {
                    patchEmitter.emit(subscriber, patchUpdate, cacheId, key, prevJson, newJson, requestId);
                } else {
                    if (!fullSet) {
                        fullUpdate.set(cacheId, eventType, key, value, requestId);
                        fullSet = true;
                    }
                    subscriber.accept(fullUpdate);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean anyGeneratesPatch(List<KeyFilteredConsumer> subscribers) {
        for (var subscriber : subscribers) {
            if (subscriber.generatesPatch()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        super.handleCounterIncremented(result);
        dispatchCounterValue(result.getStatus(), result.getCacheId(), result.getKey(), result.getCounterValue(),
                result.requestId());
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        super.handleCounterDecremented(result);
        dispatchCounterValue(result.getStatus(), result.getCacheId(), result.getKey(), result.getCounterValue(),
                result.requestId());
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        super.handleCounterSet(result);
        dispatchCounterValue(result.getStatus(), result.getCacheId(), result.getKey(), result.getCounterValue(),
                result.requestId());
    }

    /** Fan a counter value out to a cache's subscribers as an {@code ADD_ITEM} event, unless the change failed. */
    private void dispatchCounterValue(CacheOperationStatus status, Reusable<?> cacheId, Reusable<?> key, long value,
                                      RequestId requestId) {
        if (status != CacheOperationStatus.SUCCESS) {
            return;
        }
        dispatchCounter.set(value);
        dispatchShared(status, cacheId, key, CacheUpdateEvent.EventType.ADD_ITEM, dispatchCounter, requestId);
    }
}
