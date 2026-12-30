package com.bhf.aeroncache.gateway.services;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.gateway.services.near.GatewayNearCacheCoordinator;
import com.bhf.aeroncache.gateway.services.near.NearCachePriming;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.NoOpGatewayMetrics;
import com.bhf.aeroncache.gateway.model.*;
import com.bhf.aeroncache.gateway.services.near.NearCacheSubscriptions;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.CacheResponseBytesMapObservers;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.subscription.SubscriberCounts;
import lombok.extern.log4j.Log4j2;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Fan-out subscription publisher for the gateway. Many gateway client sessions share one cluster subscription per
 * {@code (cacheId, key, mode)}, and each session receives only the keys it asked for.
 *
 * <p>With a near cache configured, hydrating subscriptions are served from the warm local copy (immediately, or
 * once an in-flight prime lands) instead of a per-subscriber cluster snapshot, and PATCH subscribers riding the
 * warm copy receive locally generated merge-patch deltas. The near cache lifecycle is owned by a
 * {@link GatewayNearCacheCoordinator}, exposed through {@link #nearCache()}.
 *
 * <p>Threading: subscribe, unsubscribe and close run on the gateway ingress thread; cluster results and streaming
 * events on the cluster egress thread. {@link GatewayStreamUpdate} carriers are single-thread owned, so
 * {@code streamUpdate} is only used on the egress thread, and each write back to a session goes through the
 * {@link GatewaySessionSink} of the thread making it.
 */
@Log4j2
public class GatewaySubscriptionPublisher<I extends Reusable, K extends Reusable, V extends Reusable>
        extends ObservingCacheRequestPublisher<I, K, V, String, String, String>
        implements GatewayStatusHandler, GatewaySubscriptions {

    private final boolean concurrent;
    // Byte-keyed by cacheId so a live update probes it with its own byte-backed flyweight, no String decode on the
    // fan-out path. Keys are owning ReusableBytes inserted on subscribe; a non-concurrent publisher probes with one
    // shared buffer, a concurrent one allocates a probe per lookup.
    private final Map<ReusableBytes, List<KeyFilteredConsumer>> cacheSubscriptions;
    private final ReusableBytes sharedCacheIdProbe = new ReusableBytes();
    private final Set<String> clusterSubscriptionKeys;
    private final SubscriberCounts subscriberCounts = new SubscriberCounts();
    private final GatewayStreamUpdate streamUpdate = new GatewayStreamUpdate();
    private final GatewayNearCacheCoordinator nearCache;

    private GatewayMetrics metrics = new NoOpGatewayMetrics();
    private String metricsDomain = "cache";

    public GatewaySubscriptionPublisher(CacheRequestPublisher rbPublisher) {
        this(rbPublisher, null, null);
    }

    /**
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the near cache session id (required when {@code nearCacheManager} is non-null).
     */
    public GatewaySubscriptionPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                        String nearCacheSessionId) {
        this(rbPublisher, nearCacheManager, nearCacheSessionId, true);
    }

    /**
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the near cache session id (required when {@code nearCacheManager} is non-null).
     * @param concurrent         {@code true} for thread-safe subscription/observer bookkeeping (registration and
     *                           resolution on different threads); {@code false} when a single agent thread owns
     *                           every access, which drops the concurrency overhead.
     */
    public GatewaySubscriptionPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                        String nearCacheSessionId, boolean concurrent) {
        super(rbPublisher, new CacheResponseBytesMapObservers<>(concurrent));
        this.concurrent = concurrent;
        this.cacheSubscriptions = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
        this.clusterSubscriptionKeys = concurrent ? ConcurrentHashMap.newKeySet() : new HashSet<>();
        this.nearCache = new GatewayNearCacheCoordinator(nearCacheManager, nearCacheSessionId,
                nearCacheSubscriptions(), concurrent);
    }

    /** A new, empty subscriber list for a cache: lock-free when shared across threads, plain otherwise. */
    private List<KeyFilteredConsumer> newSubscriberList() {
        return concurrent ? new CopyOnWriteArrayList<>() : new ArrayList<>();
    }

    public GatewayNearCacheCoordinator nearCache() {
        return nearCache;
    }

    /**
     * Wire the metrics sink for the subscription gauges. Called once at startup, before the ingress agent starts;
     * the initial publish registers and zeroes the gauges.
     *
     * @param domain the cache domain tag for the gauges ({@code cache} or {@code counters}).
     */
    public void setMetrics(GatewayMetrics metrics, String domain) {
        this.metrics = metrics;
        this.metricsDomain = domain;
        nearCache.setMetrics(metrics, domain);
        publishSubscriptionMetrics();
    }

    /** The subscriptions the near cache coordinator drives, registered here to share de-duplication and fan-out. */
    private NearCacheSubscriptions nearCacheSubscriptions() {
        return new NearCacheSubscriptions() {
            @Override
            public void subscribe(String sessionId, String cacheId, boolean sendSnapshot,
                                  Consumer<GatewayStreamUpdate> updates, Consumer<Boolean> onSnapshotComplete) {
                var request = new SubscribeRequest(List.of(cacheId), null, SubscriptionMode.FULL, sessionId,
                        UUID.randomUUID().toString());
                var sink = new GatewaySessionSink(updates, () -> { }, failure -> { });
                subscribeAtCluster(request, sendSnapshot, () -> { }, sink, onSnapshotComplete);
            }

            @Override
            public void unsubscribe(String sessionId, String cacheId) {
                unsubscribeSession(null, UUID.randomUUID().toString(), sessionId, cacheId);
            }

            @Override
            public void clear() {
                clusterSubscriptionKeys.clear();
                for (var cacheKey : new ArrayList<>(cacheSubscriptions.keySet())) {
                    cacheSubscriptions.computeIfPresent(cacheKey, (id, subscribers) -> {
                        subscribers.forEach(GatewaySubscriptionPublisher.this::countRemoved);
                        return null;
                    });
                }
                publishSubscriptionMetrics();
            }

            @Override
            public void warmCachesChanged() {
                publishSubscriptionMetrics();
            }
        };
    }

    /** Publish the subscription gauges, excluding the internal near cache session so they reflect client traffic. */
    private void publishSubscriptionMetrics() {
        metrics.setSubscriptions(metricsDomain, subscriberCounts.wholeSubscriptions(),
                subscriberCounts.keyedSubscriptions(), subscriberCounts.sessions());
        if (nearCache.isNearCacheEnabled()) {
            metrics.setNearCache(metricsDomain, nearCache.warmCacheCount(), subscriberCounts.wholeSessions(),
                    subscriberCounts.keyedSessions(), subscriberCounts.patchSessions());
        }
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

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    @Override
    public void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                                 List<String> cacheIds, String sessionId, String requestId, boolean sendSnapshot) {
        subscribeToCache(cluster, ingress, egress, cacheIds, null, SubscriptionMode.FULL, sessionId, requestId, sendSnapshot);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Called on the gateway ingress thread. Callbacks made while handling the subscribe (near cache replays, the
     * ack when nothing is sent to the cluster) go to {@code ingress}; callbacks from the cluster go to {@code egress}.
     */
    @Override
    public void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                                 List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                                 String requestId, boolean sendSnapshot) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var request = new SubscribeRequest(cacheIds, keys, effectiveMode, sessionId, requestId);
        var nearHydrationEligible = nearCache.isNearCacheEnabled() && sendSnapshot
                && !nearCache.isInternalSession(sessionId);
        if (!nearHydrationEligible) {
            subscribeWithoutNearHydration(request, sendSnapshot, ingress, egress);
        } else if (request.isWholeCacheFull()) {
            subscribeWholeCacheFromNearCache(request, ingress, egress);
        } else {
            subscribeKeyedOrPatchFromNearCache(request, ingress, egress);
        }
    }

    /**
     * Serve a non-hydrating subscription, or any subscription when the near cache is off. On already-warm caches it
     * rides the near cache session's cluster subscription instead of opening its own: like a non-hydrating cluster
     * subscription it gets no snapshot, only live updates for its keys (as locally generated deltas for PATCH).
     */
    private void subscribeWithoutNearHydration(SubscribeRequest request, boolean sendSnapshot,
                                               GatewaySessionSink ingress, GatewaySessionSink egress) {
        if (!nearCache.isInternalSession(request.sessionId()) && nearCache.allWarm(request.cacheIds())) {
            rideSharedSubscription(request, request.generatesPatch(), ingress.ack(), egress.updates());
            request.distinctCaches().forEach(cacheId -> metrics.onNearSubscriptionServed(metricsDomain, request.isKeyed()));
            return;
        }
        subscribeAtCluster(request, sendSnapshot, ingress.ack(), egress, succeeded -> { });
    }

    /**
     * Serve a hydrating key-based or PATCH subscription. Only a primed cache has a complete local copy to replay keys
     * or a PATCH baseline from; otherwise it goes to the cluster, whose snapshot for these {@code (cacheId, key, mode)}
     * combinations is not a duplicate of the whole-cache prime.
     */
    private void subscribeKeyedOrPatchFromNearCache(SubscribeRequest request, GatewaySessionSink ingress,
                                                    GatewaySessionSink egress) {
        var distinctCaches = request.distinctCaches();
        if (!distinctCaches.stream().allMatch(nearCache::isPrimed)) {
            subscribeAtCluster(request, true, ingress.ack(), egress, succeeded -> { });
            return;
        }
        rideSharedSubscription(request, request.generatesPatch(), ingress.ack(), egress.updates());
        var keysByCache = groupKeysByCache(request.cacheIds(), request.keys());
        for (var cacheId : distinctCaches) {
            hydrateOnIngress(cacheId, keysByCache.get(cacheId), request, ingress);
        }
    }

    /**
     * Serve a hydrating whole-cache FULL subscription, each cache by its prime state: primed caches are hydrated from
     * the local copy now, priming caches once their prime lands, and cold caches are primed by this subscriber. Only
     * the first subscriber to a cache asks the cluster for a snapshot, since a second would send the whole cache again.
     */
    private void subscribeWholeCacheFromNearCache(SubscribeRequest request, GatewaySessionSink ingress,
                                                  GatewaySessionSink egress) {
        var caches = nearCache.classifyByPrimeState(request.distinctCaches());
        var ackOnce = runOnce(ingress.ack());
        // When priming cold caches, the ack waits for their cluster confirmation.
        Runnable rideAck = caches.cold().isEmpty() ? ackOnce : () -> { };
        hydratePrimedCaches(request, caches.ready(), rideAck, ingress, egress);
        deferPrimingCaches(request, caches.priming(), rideAck, ingress, egress);
        primeColdCaches(request, caches.cold(), ackOnce, egress);
    }

    private void hydratePrimedCaches(SubscribeRequest request, List<String> primedCaches, Runnable ack,
                                     GatewaySessionSink ingress, GatewaySessionSink egress) {
        if (primedCaches.isEmpty()) {
            return;
        }
        rideSharedSubscription(request.wholeCacheFull(primedCaches), false, ack, egress.updates());
        for (var cacheId : primedCaches) {
            hydrateOnIngress(cacheId, null, request, ingress);
        }
    }

    /**
     * Ride priming caches for live updates now and hydrate when their prime lands. A prime that lands first can't
     * drop the subscriber: it is hydrated straight away instead.
     */
    private void deferPrimingCaches(SubscribeRequest request, Map<String, NearCachePriming> primingByCache,
                                    Runnable ack, GatewaySessionSink ingress, GatewaySessionSink egress) {
        if (primingByCache.isEmpty()) {
            return;
        }
        rideSharedSubscription(request.wholeCacheFull(List.copyOf(primingByCache.keySet())), false, ack, egress.updates());
        primingByCache.forEach((cacheId, priming) -> nearCache.deferOrHydrate(priming,
                new DeferredHydration(cacheId, request.requestId(), egress), ingress.updates()));
    }

    /**
     * Prime cold caches from this subscriber's cluster snapshot, teed into the near cache. When the snapshot lands
     * each cache is settled: marked primed, hydrating the subscribers waiting on it, or rolled back.
     */
    private void primeColdCaches(SubscribeRequest request, List<String> coldCaches, Runnable ack,
                                 GatewaySessionSink egress) {
        if (coldCaches.isEmpty()) {
            return;
        }
        var primerSink = new GatewaySessionSink(nearCache.tee(egress.updates()), egress.ack(), egress.failure());
        subscribeAtCluster(request.wholeCacheFull(coldCaches), true, ack, primerSink,
                succeeded -> coldCaches.forEach(cacheId -> nearCache.settlePrime(cacheId, succeeded)));
        nearCache.pinPrimedCaches(coldCaches);
    }

    private void hydrateOnIngress(String cacheId, Set<String> keys, SubscribeRequest request, GatewaySessionSink ingress) {
        nearCache.hydrateOnIngress(cacheId, keys, request.requestId(), request.isKeyed(), ingress.updates());
    }

    private static Runnable runOnce(Runnable delegate) {
        // A once guard, not a concurrency primitive: created and run only on the single gateway agent thread.
        var done = new boolean[1];
        return () -> {
            if (!done[0]) {
                done[0] = true;
                delegate.run();
            }
        };
    }

    /** Register the session's subscribers on a cluster subscription that already delivers their updates, and ack. */
    private void rideSharedSubscription(SubscribeRequest request, boolean generatePatch, Runnable ack,
                                        Consumer<GatewayStreamUpdate> updates) {
        registerSubscribers(request, generatePatch, updates, (cacheId, keys) -> { });
        ack.run();
        publishSubscriptionMetrics();
    }

    /**
     * Register the session's subscribers and send a cluster subscribe for each {@code (cacheId, key, mode)} not yet
     * subscribed (or all of them, when a snapshot is wanted). If nothing needs sending, {@code ackIfNothingSent} runs
     * straight away; otherwise the ack goes through {@code egress} on cluster confirmation. {@code onSnapshotComplete}
     * is called once, with whether the snapshot fully landed.
     */
    private void subscribeAtCluster(SubscribeRequest request, boolean sendSnapshot, Runnable ackIfNothingSent,
                                    GatewaySessionSink egress, Consumer<Boolean> onSnapshotComplete) {
        var batch = new ClusterSubscribeBatch();
        registerSubscribers(request, false, egress.updates(),
                (cacheId, keys) -> claimClusterSubscriptions(cacheId, keys, request.mode(), sendSnapshot, batch));
        if (batch.isEmpty()) {
            ackIfNothingSent.run();
            onSnapshotComplete.accept(true);
        } else {
            sendCacheSubscriptionRequest(request.requestId(), batch, sendSnapshot, egress, onSnapshotComplete);
        }
        publishSubscriptionMetrics();
    }

    /**
     * Add the session's subscriber to each cache, running {@code onRegistered} atomically with the add. Removing a
     * cache's last subscriber is atomic on the same entry (see {@link #removeSubscriber}), so a new subscriber is
     * never added to a list being dropped, and its cluster subscriptions are never forgotten as it claims them.
     */
    private void registerSubscribers(SubscribeRequest request, boolean generatePatch,
                                     Consumer<GatewayStreamUpdate> updates,
                                     BiConsumer<String, Set<String>> onRegistered) {
        groupKeysByCache(request.cacheIds(), request.keys()).forEach((cacheId, keys) -> {
            log.info("Adding subscription for cache {}, keys {}, session {}", cacheId, keys, request.sessionId());
            var subscriber = new KeyFilteredConsumer(request.sessionId(), keys.isEmpty() ? null : toByteKeys(keys),
                    generatePatch, updates);
            // An owning byte key for the map; discarded by compute when the cache already has an (equal) key.
            var cacheKey = new ReusableBytes();
            cacheKey.copyFromUtf8(cacheId);
            cacheSubscriptions.compute(cacheKey, (id, subscribers) -> {
                var current = (subscribers == null) ? newSubscriberList() : subscribers;
                onRegistered.accept(cacheId, keys);
                // The near cache session outlives a deleted cache, so it may already be here when the cache is re-primed.
                if (!nearCache.isInternalSession(request.sessionId()) || !hasSession(current, request.sessionId())) {
                    current.add(subscriber);
                    countAdded(subscriber);
                }
                return current;
            });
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

    /** A reusable probe over a String cacheId for a byte-keyed lookup; a fresh one when shared across threads. */
    private ReusableBytes cacheIdProbe(String cacheId) {
        final ReusableBytes probe = concurrent ? new ReusableBytes() : sharedCacheIdProbe;
        probe.copyFromUtf8(cacheId);
        return probe;
    }

    /** Record a cache's cluster subscriptions, batching those to send: new ones, or all of them for a snapshot. */
    private void claimClusterSubscriptions(String cacheId, Set<String> keys, SubscriptionMode mode,
                                           boolean sendSnapshot, ClusterSubscribeBatch batch) {
        var keysOrWholeCache = keys.isEmpty() ? Collections.<String>singleton(null) : keys;
        for (var key : keysOrWholeCache) {
            var isNew = clusterSubscriptionKeys.add(clusterSubscriptionKey(cacheId, key, mode));
            if (sendSnapshot || isNew) {
                batch.add(cacheId, key, mode);
            }
        }
    }

    /** Encode a subscriber's keys into owning byte keys once at registration, so a live byte-backed key matches by content. */
    private static Set<ReusableBytes> toByteKeys(Set<String> keys) {
        var byteKeys = new HashSet<ReusableBytes>(keys.size());
        for (var key : keys) {
            var byteKey = new ReusableBytes();
            byteKey.copyFromUtf8(key);
            byteKeys.add(byteKey);
        }
        return byteKeys;
    }

    /** Group the keys by cache, in encounter order; an empty key set means the whole cache. */
    private static Map<String, Set<String>> groupKeysByCache(List<String> cacheIds, List<String> keys) {
        var keysByCache = new LinkedHashMap<String, Set<String>>();
        for (var i = 0; i < cacheIds.size(); i++) {
            var cacheKeys = keysByCache.computeIfAbsent(cacheIds.get(i), cacheId -> new LinkedHashSet<>());
            var key = (keys == null) ? null : keys.get(i);
            if (key != null) {
                cacheKeys.add(key);
            }
        }
        return keysByCache;
    }

    /**
     * Send one cluster subscribe and handle its results on the egress thread. It is a single atomic command, so it is
     * acked once, on the first confirmed result. A duplicate counts as confirmed: the cluster session was already
     * subscribed, and the cluster still sends the whole snapshot. The snapshot may arrive in several batches;
     * {@code onSnapshotComplete} is called once, on the last or on a failure.
     */
    private void sendCacheSubscriptionRequest(String requestId, ClusterSubscribeBatch batch, boolean sendSnapshot,
                                              GatewaySessionSink egress, Consumer<Boolean> onSnapshotComplete) {
        log.info("Sending request to cluster to subscribe to caches {}, keys {}, modes {}",
                batch.cacheIds(), batch.keys(), batch.modes());
        // Once guards for the single result callback, which fires per result batch on the agent thread only.
        var acked = new boolean[1];
        var completed = new boolean[1];
        sendCacheSubscribe(requestId, batch.cacheIds(), batch.keys(), batch.modes(), sendSnapshot, result -> {
            var status = result.getStatus();
            var confirmed = (status == CacheOperationStatus.SUCCESS
                    || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION);
            if (!confirmed) {
                log.warn("Couldn't subscribe to caches {}, status={}; failing the session", batch.cacheIds(), status);
                egress.failure().accept(null);
            } else if (status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                log.info("Already subscribed to caches {}", batch.cacheIds());
            }
            if (confirmed && !acked[0]) {
                acked[0] = true;
                egress.ack().run();
            }
            streamSnapshotEntries(result, requestId, egress.updates());
            var isLastResult = !confirmed || result.isEob();
            if (isLastResult && !completed[0]) {
                completed[0] = true;
                onSnapshotComplete.accept(confirmed);
            }
        });
    }

    private void streamSnapshotEntries(CacheSubscriptionResult<I, K, V> result, String requestId,
                                       Consumer<GatewayStreamUpdate> updates) {
        var entries = result.getEntries();
        if (entries == null || entries.isEmpty()) {
            return;
        }
        var cacheId = result.getCacheId();
        entries.forEach((key, value) -> {
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, egressValue(value), requestId);
            updates.accept(streamUpdate);
        });
    }

    /**
     * Send the cluster unsubscribe for a cache whose last subscriber has gone. Local state is already dropped, so the
     * confirmation only logs: changing state here would wipe a subscriber that has since re-registered.
     */
    private void sendCacheUnsubscribeRequest(String requestId, String cacheId) {
        sendCacheUnsubscribe(requestId, cacheId, result -> {
            if (result.getStatus() != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't unsubscribe from cache {}, request ID {}", cacheId, requestId);
            }
        });
    }

    @Override
    public void handleClosed(AeronCache cluster, String requestId, String sessionId) {
        // Copy the key set: removeSubscriber drops a cache's entry via computeIfPresent when its last subscriber
        // goes, which would be a ConcurrentModificationException while iterating a plain (non-concurrent) map.
        for (var cacheKey : new ArrayList<>(cacheSubscriptions.keySet())) {
            removeSubscriber(requestId, sessionId, cacheKey.asString());
        }
        publishSubscriptionMetrics();
    }

    /** Remove one session's subscription to one cache, unsubscribing at the cluster if it was the last subscriber. */
    public void unsubscribeSession(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        if (removeSubscriber(requestId, sessionId, cacheId)) {
            publishSubscriptionMetrics();
        }
    }

    /**
     * Remove a session's subscriber from a cache. Removing the last one drops the cache, forgets its cluster
     * subscriptions and sends the cluster unsubscribe, all atomically with {@link #registerSubscribers} on the same
     * cache. A concurrent subscriber is therefore either added first (so the cache stays), or added afterwards with a
     * fresh cluster subscribe that goes out after this unsubscribe.
     *
     * @return true if the session was subscribed to the cache.
     */
    private boolean removeSubscriber(String requestId, String sessionId, String cacheId) {
        var removed = new boolean[1];
        cacheSubscriptions.computeIfPresent(cacheIdProbe(cacheId), (id, subscribers) -> {
            if (!removeSessionFrom(subscribers, sessionId)) {
                return subscribers;
            }
            removed[0] = true;
            log.info("Removed gateway session {} subscription to cacheId {}", sessionId, cacheId);
            if (!subscribers.isEmpty()) {
                return subscribers;
            }
            log.info("Removed last gateway subscription on cacheId {}", cacheId);
            forgetClusterSubscriptions(cacheId);
            sendCacheUnsubscribeRequest(requestId, cacheId);
            return null;
        });
        return removed[0];
    }

    private void forgetClusterSubscriptions(String cacheId) {
        var prefix = cacheId + '\u0001';
        clusterSubscriptionKeys.removeIf(subscriptionKey -> subscriptionKey.startsWith(prefix));
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> result) {
        super.handleCacheCleared(result);
        var cacheId = result.getCacheId();
        streamUpdate.set(cacheId, CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, result.requestId());
        dispatchStreamUpdate(result.getStatus(), cacheId, null);
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> result) {
        super.handleCacheDeleted(result);
        var cacheId = result.getCacheId();
        nearCache.onCacheDeleted(text(cacheId));
        streamUpdate.set(cacheId, CacheUpdateEvent.EventType.DELETE_CACHE, null, null, result.requestId());
        dispatchStreamUpdate(result.getStatus(), cacheId, null);
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> result) {
        super.handleCacheEntryRemoved(result);
        var cacheId = result.getCacheId();
        var key = result.getKey();
        streamUpdate.set(cacheId, CacheUpdateEvent.EventType.REMOVE_ITEM, key, null, result.requestId());
        dispatchStreamUpdate(result.getStatus(), cacheId, key);
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> result) {
        var cacheId = result.getCacheId();
        var subscribers = subscribersFor(cacheId);
        if (subscribers == null) {
            return;
        }
        var key = result.getKey();
        var value = egressValue(result.getValue());
        var requestId = result.requestId();
        var fromClusterPatch = result.isPatch();
        var eventType = fromClusterPatch ? CacheUpdateEvent.EventType.PATCH_ITEM : CacheUpdateEvent.EventType.ADD_ITEM;
        // Build the (allocating) baseline/newJson only when a subscriber wants a patch. It must be read before the near
        // cache session, itself a subscriber, overwrites the baseline with the new value - hence before the dispatch loop.
        String previousJson = null;
        String newJson = null;
        if (!fromClusterPatch && hasPatchSubscriber(subscribers)) {
            previousJson = nearCache.patchEmitter().baseline(fromClusterPatch, cacheId, key);
            newJson = text(result.getValue());
        }
        // Non-concurrent hot path index-walks to avoid a per-update iterator; the concurrent variant must keep its
        // CopyOnWriteArrayList snapshot iterator, since an index walk could run off the end on a mid-dispatch change.
        if (concurrent) {
            for (var subscriber : subscribers) {
                dispatchEntryUpdate(subscriber, cacheId, key, value, eventType, requestId, fromClusterPatch,
                        previousJson, newJson);
            }
        } else {
            for (int i = 0, n = subscribers.size(); i < n; i++) {
                dispatchEntryUpdate(subscribers.get(i), cacheId, key, value, eventType, requestId, fromClusterPatch,
                        previousJson, newJson);
            }
        }
    }

    /** Deliver one entry update to one subscriber: a locally generated merge patch for a patch subscriber, else the whole value. */
    private void dispatchEntryUpdate(KeyFilteredConsumer subscriber, Reusable<?> cacheId, Reusable<?> key, Object value,
                                     CacheUpdateEvent.EventType eventType, RequestId requestId, boolean fromClusterPatch,
                                     String previousJson, String newJson) {
        if (!subscriber.matches(key)) {
            return;
        }
        try {
            if (subscriber.generatesPatch() && !fromClusterPatch && newJson != null) {
                nearCache.patchEmitter().emit(subscriber, streamUpdate, cacheId, key, previousJson, newJson, requestId);
            } else {
                streamUpdate.set(cacheId, eventType, key, value, requestId);
                subscriber.accept(streamUpdate);
            }
        } catch (Exception e) {
            log.warn("Error dispatching entry update for cache {} to session {}", cacheId, subscriber.getId(), e);
        }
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

    /** Deliver a counter value to the cache's subscribers as an {@code ADD_ITEM}, unless the change failed. */
    private void dispatchCounterValue(CacheOperationStatus status, I cacheId, K key, Object counterValue,
                                      RequestId requestId) {
        if (status != CacheOperationStatus.SUCCESS) {
            return;
        }
        streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, counterValue, requestId);
        dispatchStreamUpdate(status, cacheId, key);
    }

    /** Render a reusable id/key/value as text, regardless of whether it is String- or buffer-backed. */
    private static String text(Reusable field) {
        return field instanceof TextValue textValue ? textValue.asText() : String.valueOf(field.value());
    }

    /** Whether any subscriber generates merge patches, so the allocating baseline/newJson is only built when needed. */
    private boolean hasPatchSubscriber(List<KeyFilteredConsumer> subscribers) {
        if (concurrent) {
            for (var subscriber : subscribers) {
                if (subscriber.generatesPatch()) {
                    return true;
                }
            }
            return false;
        }
        for (int i = 0, n = subscribers.size(); i < n; i++) {
            if (subscribers.get(i).generatesPatch()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The value carried on a stream update for egress: the raw buffer-backed field (written zero-copy) when it is one,
     * else its text form. Safe to hand out the reused flyweight: the near cache tee copies a stable String before storing.
     */
    private static Object egressValue(Reusable field) {
        return field instanceof ReusableBytes ? field : text(field);
    }

    /** A cache's subscribers, probed by the update's own byte-backed cacheId flyweight (no String decode). */
    @SuppressWarnings("SuspiciousMethodCalls")
    private List<KeyFilteredConsumer> subscribersFor(Reusable<?> cacheId) {
        return cacheSubscriptions.get(cacheId);
    }

    /**
     * Deliver {@code streamUpdate} to a cache's subscribers, only those wanting {@code key} unless it is null. If the
     * operation failed, only the near cache session gets it: the cluster doesn't have the key or cache, so the local
     * copy shouldn't either, but nothing changed for clients.
     */
    private void dispatchStreamUpdate(CacheOperationStatus status, Reusable<?> cacheId, Reusable<?> key) {
        var subscribers = subscribersFor(cacheId);
        if (subscribers == null) {
            return;
        }
        // See the entry-update dispatch loop: index-walk the non-concurrent list, snapshot-iterate the concurrent one.
        if (concurrent) {
            for (var subscriber : subscribers) {
                deliverStreamUpdate(status, subscriber, cacheId, key);
            }
        } else {
            for (int i = 0, n = subscribers.size(); i < n; i++) {
                deliverStreamUpdate(status, subscribers.get(i), cacheId, key);
            }
        }
    }

    private void deliverStreamUpdate(CacheOperationStatus status, KeyFilteredConsumer subscriber,
                                     Reusable<?> cacheId, Reusable<?> key) {
        if (status != CacheOperationStatus.SUCCESS && !nearCache.isInternalSession(subscriber.getId())) {
            return;
        }
        if (key != null && !subscriber.matches(key)) {
            return;
        }
        try {
            subscriber.accept(streamUpdate);
        } catch (Exception e) {
            log.warn("Error dispatching {} for cache {} to session {}", streamUpdate.eventType(), cacheId,
                    subscriber.getId(), e);
        }
    }
}
