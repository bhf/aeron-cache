package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.NearPatchOutcome;
import com.bhf.aeroncache.gateway.metrics.NoOpGatewayMetrics;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.patch.MergePatchComputer;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Fan-out subscription publisher for the gateway. Many gateway client sessions share one cluster subscription per
 * {@code (cacheId, key, mode)}, and each session receives only the keys it asked for.
 *
 * <p>With a near cache configured, hydrating subscriptions are served from the warm local copy (immediately, or
 * once an in-flight prime lands) instead of a per-subscriber cluster snapshot, and PATCH subscribers riding the
 * warm copy receive locally generated merge-patch deltas.
 *
 * <p>Threading: subscribe, unsubscribe and close run on the gateway ingress thread; cluster results and streaming
 * events on the cluster egress thread; near cache priming and stopping on HTTP threads. {@link GatewayStreamUpdate}
 * carriers are single-thread owned, so {@code streamUpdate} is only used on the egress thread and
 * {@code replayUpdate} only on the ingress thread, and each write back to a session goes through the
 * {@link GatewaySessionSink} of the thread making it.
 */
@Log4j2
public class GatewaySubscriptionPublisher<I extends Reusable, K extends Reusable, V extends Reusable>
        extends ObservingCacheRequestPublisher<I, K, V, String, String, String>
        implements GatewayStatusHandler, GatewaySubscriptions, NearCacheReprimer {

    private static final MergePatchComputer MERGE_PATCH_COMPUTER = ServiceLoader.load(MergePatchComputer.class)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No MergePatchComputer found."));

    private final Map<String, List<KeyFilteredConsumer>> cacheSubscriptions = new ConcurrentHashMap<>();
    private final Set<String> clusterSubscriptionKeys = ConcurrentHashMap.newKeySet();
    private final GatewayStreamUpdate streamUpdate = new GatewayStreamUpdate();
    private final GatewayStreamUpdate replayUpdate = new GatewayStreamUpdate();

    private final NearCacheManager<Object> nearCacheManager;
    private final String nearCacheSessionId;
    private final Set<String> nearWarmCaches = ConcurrentHashMap.newKeySet();
    private final Map<String, NearCachePriming> primingCaches = new ConcurrentHashMap<>();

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
        super(rbPublisher);
        this.nearCacheManager = nearCacheManager;
        this.nearCacheSessionId = nearCacheSessionId;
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
        publishSubscriptionMetrics();
    }

    /** Publish the subscription gauges, excluding the internal near cache session so they reflect client traffic. */
    private void publishSubscriptionMetrics() {
        var clientSubscribers = cacheSubscriptions.values().stream()
                .flatMap(List::stream)
                .filter(subscriber -> !isNearCacheSession(subscriber.getId()))
                .toList();
        var keyedCount = clientSubscribers.stream().filter(KeyFilteredConsumer::isKeyed).count();
        var wholeCacheCount = clientSubscribers.size() - keyedCount;
        metrics.setSubscriptions(metricsDomain, wholeCacheCount, keyedCount,
                distinctSessions(clientSubscribers, subscriber -> true));
        if (isNearCacheEnabled()) {
            metrics.setNearCache(metricsDomain, nearWarmCaches.size(),
                    distinctSessions(clientSubscribers, subscriber -> !subscriber.isKeyed()),
                    distinctSessions(clientSubscribers, KeyFilteredConsumer::isKeyed),
                    distinctSessions(clientSubscribers, KeyFilteredConsumer::generatesPatch));
        }
    }

    private static long distinctSessions(List<KeyFilteredConsumer> subscribers, Predicate<KeyFilteredConsumer> filter) {
        return subscribers.stream().filter(filter).map(KeyFilteredConsumer::getId).distinct().count();
    }

    public boolean isNearCacheEnabled() {
        return nearCacheManager != null;
    }

    private boolean isNearCacheSession(String sessionId) {
        return Objects.equals(sessionId, nearCacheSessionId);
    }

    /** Whether the near cache holds a local copy of every one of the caches (never true for no caches). */
    private boolean allCachesWarm(List<String> cacheIds) {
        return isNearCacheEnabled() && !cacheIds.isEmpty()
                && new LinkedHashSet<>(cacheIds).stream().allMatch(nearCacheManager::contains);
    }

    /** Whether a cache's prime has landed, so its local copy is complete enough to hydrate a subscriber from. */
    private boolean isPrimed(String cacheId) {
        var priming = primingCaches.get(cacheId);
        return priming != null && priming.isReady();
    }

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    /**
     * One session's subscriber to one cache, receiving only the keys it asked for ({@code null} keys means the
     * whole cache). A patch-generating subscriber rides the warm copy and is sent merge-patch deltas computed
     * locally rather than whole values.
     */
    private record KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatesPatch,
                                       Consumer<GatewayStreamUpdate> delegate)
            implements IdentifiableConsumer<String, GatewayStreamUpdate> {

        @Override
        public String getId() {
            return sessionId;
        }

        @Override
        public void accept(GatewayStreamUpdate update) {
            delegate.accept(update);
        }

        boolean isKeyed() {
            return keys != null && !keys.isEmpty();
        }

        boolean matches(String key) {
            return !isKeyed() || (key != null && keys.contains(key));
        }
    }

    /** What a session asked to subscribe to; {@code keys} is parallel to {@code cacheIds}, or {@code null}. */
    private record SubscribeRequest(List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                                    String requestId) {

        boolean isKeyed() {
            return keys != null;
        }

        boolean isWholeCacheFull() {
            return keys == null && mode == SubscriptionMode.FULL;
        }

        boolean generatesPatch() {
            return mode == SubscriptionMode.PATCH;
        }

        Set<String> distinctCaches() {
            return new LinkedHashSet<>(cacheIds);
        }

        SubscribeRequest wholeCacheFull(List<String> caches) {
            return new SubscribeRequest(caches, null, SubscriptionMode.FULL, sessionId, requestId);
        }
    }

    /** The {@code (cacheId, key, mode)} combinations to send in one cluster subscribe, as parallel lists. */
    private record ClusterSubscribeBatch(List<String> cacheIds, List<String> keys, List<SubscriptionMode> modes) {

        ClusterSubscribeBatch() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        void add(String cacheId, String key, SubscriptionMode mode) {
            cacheIds.add(cacheId);
            keys.add(key);
            modes.add(mode);
        }

        boolean isEmpty() {
            return cacheIds.isEmpty();
        }
    }

    /** The caches of a whole-cache subscription split by near cache prime state. */
    private record CachesByPrimeState(List<String> ready, Map<String, NearCachePriming> priming, List<String> cold) {
    }

    /**
     * One cache's prime: whether it has landed and, until then, the subscribers waiting to be hydrated when it
     * does. Deferring (ingress thread) and marking ready (egress thread) share the monitor, so a subscriber is
     * either queued before the drain or sees the cache ready and hydrates itself.
     */
    private static final class NearCachePriming {
        private volatile boolean ready;
        private final List<DeferredHydration> pending = new ArrayList<>();

        boolean isReady() {
            return ready;
        }

        /** Queue a subscriber for hydration when the prime lands; returns false, without queueing, if it has. */
        synchronized boolean deferUnlessReady(DeferredHydration deferred) {
            if (ready) {
                return false;
            }
            pending.add(deferred);
            return true;
        }

        synchronized List<DeferredHydration> markReady() {
            ready = true;
            return drainPending();
        }

        synchronized List<DeferredHydration> drainPending() {
            var drained = List.copyOf(pending);
            pending.clear();
            return drained;
        }
    }

    /** A whole-cache subscriber riding a priming cache, to be hydrated through its egress sink once the prime lands. */
    private record DeferredHydration(String cacheId, String requestId, GatewaySessionSink egress) {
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
        var nearHydrationEligible = isNearCacheEnabled() && sendSnapshot && !isNearCacheSession(sessionId);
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
        if (!isNearCacheSession(request.sessionId()) && allCachesWarm(request.cacheIds())) {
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
        if (!distinctCaches.stream().allMatch(this::isPrimed)) {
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
     * the first subscriber to a cache asks the cluster for a snapshot, since a second would be an entry-less duplicate.
     */
    private void subscribeWholeCacheFromNearCache(SubscribeRequest request, GatewaySessionSink ingress,
                                                  GatewaySessionSink egress) {
        var caches = classifyByPrimeState(request.distinctCaches());
        var ackOnce = runOnce(ingress.ack());
        // When priming cold caches, the ack waits for their cluster confirmation.
        Runnable rideAck = caches.cold().isEmpty() ? ackOnce : () -> { };
        hydratePrimedCaches(request, caches.ready(), rideAck, ingress, egress);
        deferPrimingCaches(request, caches.priming(), rideAck, ingress, egress);
        primeColdCaches(request, caches.cold(), ackOnce, egress);
    }

    /**
     * Split caches by prime state. Claiming a cold cache is an atomic {@code putIfAbsent}, so of several concurrent
     * subscribers exactly one becomes its primer and the rest wait for that prime.
     */
    private CachesByPrimeState classifyByPrimeState(Set<String> cacheIds) {
        var caches = new CachesByPrimeState(new ArrayList<>(), new LinkedHashMap<>(), new ArrayList<>());
        for (var cacheId : cacheIds) {
            var priming = primingCaches.get(cacheId);
            if (priming == null) {
                priming = primingCaches.putIfAbsent(cacheId, new NearCachePriming());
            }
            if (priming == null) {
                caches.cold().add(cacheId);
            } else if (priming.isReady()) {
                caches.ready().add(cacheId);
            } else {
                caches.priming().put(cacheId, priming);
            }
        }
        return caches;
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
        primingByCache.forEach((cacheId, priming) -> {
            var deferred = new DeferredHydration(cacheId, request.requestId(), egress);
            if (!priming.deferUnlessReady(deferred)) {
                hydrateOnIngress(cacheId, null, request, ingress);
            }
        });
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
        var primerSink = new GatewaySessionSink(teeIntoNearCache(egress.updates()), egress.ack(), egress.failure());
        subscribeAtCluster(request.wholeCacheFull(coldCaches), true, ack, primerSink,
                succeeded -> coldCaches.forEach(cacheId -> settlePrime(cacheId, succeeded)));
        keepWarm(coldCaches);
    }

    /** Register the near cache session on newly warmed caches, so their local copy outlives the client that primed it. */
    private void keepWarm(List<String> cacheIds) {
        var warmedAny = false;
        for (var cacheId : cacheIds) {
            if (nearWarmCaches.add(cacheId)) {
                registerNearCacheSession(cacheId);
                warmedAny = true;
            }
        }
        if (warmedAny) {
            publishSubscriptionMetrics();
        }
    }

    private void hydrateOnIngress(String cacheId, Set<String> keys, SubscribeRequest request, GatewaySessionSink ingress) {
        replayNearCache(cacheId, keys, request.requestId(), replayUpdate, ingress.updates());
        metrics.onNearCacheHydrationServed(metricsDomain, request.isKeyed());
    }

    /**
     * Prime a cache's near cache before any hydrating subscriber arrives, so the first one is served from the local
     * copy. The near cache session requests the snapshot itself. An already-warm cache is left alone, which also
     * avoids a second snapshot subscribe that the cluster would reject as an entry-less duplicate.
     *
     * @return true if priming was started, false if the cache was already warm or the near cache is disabled.
     */
    public boolean primeNearCache(AeronCache cluster, String cacheId) {
        if (!isNearCacheEnabled() || !nearWarmCaches.add(cacheId)) {
            return false;
        }
        log.info("Priming near cache for cacheId {}", cacheId);
        startPrime(cacheId, () -> { });
        return true;
    }

    @Override
    public boolean reprimeNearCache(AeronCache cluster, String cacheId, Runnable onComplete) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        if (!nearWarmCaches.add(cacheId)) {
            onComplete.run();
            return true;
        }
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        startPrime(cacheId, onComplete);
        return true;
    }

    @Override
    public void clearNearCacheState() {
        if (isNearCacheEnabled()) {
            for (var cacheId : nearCacheManager.cacheIds()) {
                nearCacheManager.remove(cacheId);
            }
        }
        nearWarmCaches.clear();
        primingCaches.clear();
        clusterSubscriptionKeys.clear();
        cacheSubscriptions.clear();
        publishSubscriptionMetrics();
    }

    private void startPrime(String cacheId, Runnable onComplete) {
        primingCaches.putIfAbsent(cacheId, new NearCachePriming());
        subscribeNearCacheSession(cacheId, true, succeeded -> {
            settlePrime(cacheId, succeeded);
            onComplete.run();
        });
    }

    /**
     * Subscribe the near cache session to a cache with no snapshot of its own (the primer's snapshot warms the copy),
     * keeping the cluster subscription and local copy alive through client churn until near caching is stopped.
     */
    private void registerNearCacheSession(String cacheId) {
        log.info("Registering near cache session for cacheId {}", cacheId);
        subscribeNearCacheSession(cacheId, false, succeeded -> { });
    }

    private void subscribeNearCacheSession(String cacheId, boolean sendSnapshot, Consumer<Boolean> onSnapshotComplete) {
        var request = new SubscribeRequest(List.of(cacheId), null, SubscriptionMode.FULL, nearCacheSessionId,
                UUID.randomUUID().toString());
        var nearCacheSink = new GatewaySessionSink(this::writeToNearCache, () -> { }, failure -> { });
        subscribeAtCluster(request, sendSnapshot, () -> { }, nearCacheSink, onSnapshotComplete);
    }

    private void writeToNearCache(GatewayStreamUpdate update) {
        nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.key(), update.value());
    }

    private Consumer<GatewayStreamUpdate> teeIntoNearCache(Consumer<GatewayStreamUpdate> updates) {
        return update -> {
            writeToNearCache(update);
            updates.accept(update);
        };
    }

    /** Settle a prime once its snapshot ends: mark the cache primed if the snapshot landed, otherwise roll it back. */
    private void settlePrime(String cacheId, boolean succeeded) {
        if (succeeded) {
            markPrimedAndHydrateDeferred(cacheId);
        } else {
            rollbackPrime(cacheId);
        }
    }

    /**
     * Mark a cache primed and hydrate the subscribers waiting on it. Runs on the egress thread when the primer's
     * snapshot ends, so it replays through {@code streamUpdate} and each subscriber's egress sink.
     */
    private void markPrimedAndHydrateDeferred(String cacheId) {
        var priming = primingCaches.get(cacheId);
        if (priming == null) {
            return;
        }
        for (var deferred : priming.markReady()) {
            try {
                replayNearCache(deferred.cacheId(), null, deferred.requestId(), streamUpdate, deferred.egress().updates());
                metrics.onNearCacheHydrationServed(metricsDomain, false);
            } catch (Exception e) {
                log.warn("Error hydrating deferred subscriber for cacheId {}", deferred.cacheId(), e);
            }
        }
    }

    /**
     * Undo a prime whose snapshot didn't land (a failure, or an entry-less duplicate). The cache's prime state, warm
     * marker and local copy are dropped so the next hydrating subscriber primes it afresh, and the subscribers
     * waiting on it are failed so they can re-subscribe.
     */
    private void rollbackPrime(String cacheId) {
        var priming = primingCaches.remove(cacheId);
        nearCacheManager.remove(cacheId);
        if (nearWarmCaches.remove(cacheId)) {
            publishSubscriptionMetrics();
        }
        if (priming != null) {
            priming.drainPending().forEach(deferred -> deferred.egress().failure().accept(null));
        }
    }

    /**
     * Replay a cache's local copy to a subscriber as {@code ADD_ITEM} events, limited to {@code keys} if any.
     * {@code carrier} must be the update flyweight owned by the calling thread.
     */
    private void replayNearCache(String cacheId, Set<String> keys, String requestId, GatewayStreamUpdate carrier,
                                 Consumer<GatewayStreamUpdate> updates) {
        var nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        var allKeys = (keys == null || keys.isEmpty());
        nearCache.snapshot().forEach((key, value) -> {
            if (allKeys || keys.contains(key)) {
                carrier.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId);
                updates.accept(carrier);
            }
        });
    }

    private static Runnable runOnce(Runnable delegate) {
        var done = new AtomicBoolean(false);
        return () -> {
            if (done.compareAndSet(false, true)) {
                delegate.run();
            }
        };
    }

    public Set<String> warmNearCaches() {
        return Set.copyOf(nearWarmCaches);
    }

    /** The number of items held locally for a cache, or 0 if it isn't warm. */
    public int nearCacheItemCount(String cacheId) {
        if (!isNearCacheEnabled()) {
            return 0;
        }
        var nearCache = nearCacheManager.get(cacheId);
        return nearCache == null ? 0 : nearCache.size();
    }

    /**
     * Stop near caching a cache: unsubscribe the near cache session (releasing the cluster subscription if no client
     * remains) and drop the local copy. Client subscriptions are unaffected.
     *
     * @return true if a local copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        nearWarmCaches.remove(cacheId);
        primingCaches.remove(cacheId);
        unsubscribeSession(cluster, UUID.randomUUID().toString(), nearCacheSessionId, cacheId);
        return isNearCacheEnabled() && nearCacheManager.remove(cacheId);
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
            var subscriber = new KeyFilteredConsumer(request.sessionId(), keys.isEmpty() ? null : keys,
                    generatePatch, updates);
            cacheSubscriptions.compute(cacheId, (id, subscribers) -> {
                var current = (subscribers == null) ? new CopyOnWriteArrayList<KeyFilteredConsumer>() : subscribers;
                onRegistered.accept(id, keys);
                current.add(subscriber);
                return current;
            });
        });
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
     * acked once, on the first confirmed result (a duplicate counts as confirmed). The snapshot may arrive in several
     * batches; {@code onSnapshotComplete} is called once, on the last.
     */
    private void sendCacheSubscriptionRequest(String requestId, ClusterSubscribeBatch batch, boolean sendSnapshot,
                                              GatewaySessionSink egress, Consumer<Boolean> onSnapshotComplete) {
        log.info("Sending request to cluster to subscribe to caches {}, keys {}, modes {}",
                batch.cacheIds(), batch.keys(), batch.modes());
        var acked = new AtomicBoolean(false);
        var completed = new AtomicBoolean(false);
        sendCacheSubscribe(requestId, batch.cacheIds(), batch.keys(), batch.modes(), sendSnapshot, result -> {
            var status = result.getStatus();
            var confirmed = (status == CacheOperationStatus.SUCCESS
                    || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION);
            if (!confirmed) {
                log.warn("Couldn't subscribe to caches {}, status={}; failing the session", batch.cacheIds(), status);
                egress.failure().accept(null);
            } else if (status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                log.warn("Duplicate subscription to caches {}", batch.cacheIds());
            }
            if (confirmed && acked.compareAndSet(false, true)) {
                egress.ack().run();
            }
            streamSnapshotEntries(result, requestId, egress.updates());
            var isLastResult = (status != CacheOperationStatus.SUCCESS) || result.isEob();
            if (isLastResult && completed.compareAndSet(false, true)) {
                onSnapshotComplete.accept(status == CacheOperationStatus.SUCCESS);
            }
        });
    }

    private void streamSnapshotEntries(CacheSubscriptionResult<I, K, V> result, String requestId,
                                       Consumer<GatewayStreamUpdate> updates) {
        var entries = result.getEntries();
        if (entries == null || entries.isEmpty()) {
            return;
        }
        var cacheId = result.getCacheId().toString();
        entries.forEach((key, value) -> {
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, String.valueOf(key.value()), value.value(),
                    requestId);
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
        for (var cacheId : cacheSubscriptions.keySet()) {
            removeSubscriber(requestId, sessionId, cacheId);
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
        var removed = new AtomicBoolean(false);
        cacheSubscriptions.computeIfPresent(cacheId, (id, subscribers) -> {
            if (!subscribers.removeIf(subscriber -> subscriber.getId().equals(sessionId))) {
                return subscribers;
            }
            removed.set(true);
            log.info("Removed gateway session {} subscription to cacheId {}", sessionId, id);
            if (!subscribers.isEmpty()) {
                return subscribers;
            }
            log.info("Removed last gateway subscription on cacheId {}", id);
            forgetClusterSubscriptions(id);
            sendCacheUnsubscribeRequest(requestId, id);
            return null;
        });
        return removed.get();
    }

    private void forgetClusterSubscriptions(String cacheId) {
        var prefix = cacheId + '\u0001';
        clusterSubscriptionKeys.removeIf(subscriptionKey -> subscriptionKey.startsWith(prefix));
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> result) {
        super.handleCacheCleared(result);
        streamUpdate.set(String.valueOf(result.getCacheId()), CacheUpdateEvent.EventType.CLEAR_CACHE, null, null,
                result.getRequestId());
        dispatchStreamUpdate(result.getCacheId().value(), null);
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> result) {
        super.handleCacheDeleted(result);
        forgetDeletedNearCache(String.valueOf(result.getCacheId().value()));
        streamUpdate.set(String.valueOf(result.getCacheId()), CacheUpdateEvent.EventType.DELETE_CACHE, null, null,
                result.getRequestId());
        dispatchStreamUpdate(result.getCacheId().value(), null);
    }

    /** A deleted cache is no longer warm. Its local copy is dropped by the near cache session's delete event. */
    private void forgetDeletedNearCache(String cacheId) {
        primingCaches.remove(cacheId);
        if (nearWarmCaches.remove(cacheId)) {
            publishSubscriptionMetrics();
        }
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> result) {
        super.handleCacheEntryRemoved(result);
        var key = result.getKey().value().toString();
        streamUpdate.set(String.valueOf(result.getCacheId()), CacheUpdateEvent.EventType.REMOVE_ITEM, key, null,
                result.getRequestId());
        dispatchStreamUpdate(result.getCacheId().value(), key);
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> result) {
        var subscribers = cacheSubscriptions.get(result.getCacheId().value());
        if (subscribers == null) {
            return;
        }
        var cacheId = String.valueOf(result.getCacheId());
        var key = result.getKey().value().toString();
        var value = result.getValue().value();
        var requestId = result.getRequestId();
        var fromClusterPatch = result.isPatch();
        var eventType = fromClusterPatch ? CacheUpdateEvent.EventType.PATCH_ITEM : CacheUpdateEvent.EventType.ADD_ITEM;
        // Read before the near cache session, itself a subscriber, overwrites it with the new value.
        var previousJson = fromClusterPatch ? null : warmCopyJson(cacheId, key);
        var newJson = (value instanceof String json) ? json : null;
        for (var subscriber : subscribers) {
            if (!subscriber.matches(key)) {
                continue;
            }
            try {
                if (subscriber.generatesPatch() && !fromClusterPatch && newJson != null) {
                    emitNearPatch(subscriber, cacheId, key, previousJson, newJson, requestId);
                } else {
                    streamUpdate.set(cacheId, eventType, key, value, requestId);
                    subscriber.accept(streamUpdate);
                }
            } catch (Exception e) {
                log.warn("Error dispatching entry update for cache {} to session {}", cacheId, subscriber.getId(), e);
            }
        }
    }

    private String warmCopyJson(String cacheId, String key) {
        if (!isNearCacheEnabled()) {
            return null;
        }
        var nearCache = nearCacheManager.get(cacheId);
        return (nearCache != null && nearCache.get(key) instanceof String json) ? json : null;
    }

    /**
     * Send a patch-generating subscriber a merge-patch delta from the warm copy's previous value, or the whole value
     * when the key is new (baseline) or no valid patch can be built (fallback). An empty delta is suppressed.
     */
    private void emitNearPatch(KeyFilteredConsumer subscriber, String cacheId, String key, String previousJson,
                               String newJson, String requestId) {
        if (previousJson == null) {
            sendNearPatchUpdate(subscriber, CacheUpdateEvent.EventType.ADD_ITEM, cacheId, key, newJson, requestId,
                    NearPatchOutcome.BASELINE);
            return;
        }
        var patch = MERGE_PATCH_COMPUTER.computeMergePatch(previousJson, newJson);
        if (patch.isDelta()) {
            sendNearPatchUpdate(subscriber, CacheUpdateEvent.EventType.PATCH_ITEM, cacheId, key, patch.delta(),
                    requestId, NearPatchOutcome.DELTA);
        } else if (patch.isFailed()) {
            sendNearPatchUpdate(subscriber, CacheUpdateEvent.EventType.ADD_ITEM, cacheId, key, newJson, requestId,
                    NearPatchOutcome.FULL_FALLBACK);
        } else {
            metrics.onNearPatch(metricsDomain, NearPatchOutcome.SUPPRESSED);
        }
    }

    private void sendNearPatchUpdate(KeyFilteredConsumer subscriber, CacheUpdateEvent.EventType eventType,
                                     String cacheId, String key, Object value, String requestId,
                                     NearPatchOutcome outcome) {
        streamUpdate.set(cacheId, eventType, key, value, requestId);
        subscriber.accept(streamUpdate);
        metrics.onNearPatch(metricsDomain, outcome);
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        super.handleCounterIncremented(result);
        dispatchCounterValue(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        super.handleCounterDecremented(result);
        dispatchCounterValue(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        super.handleCounterSet(result);
        dispatchCounterValue(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    private void dispatchCounterValue(I cacheId, K key, Object counterValue, String requestId) {
        var keyText = key.value().toString();
        streamUpdate.set(String.valueOf(cacheId), CacheUpdateEvent.EventType.ADD_ITEM, keyText, counterValue, requestId);
        dispatchStreamUpdate(cacheId.value(), keyText);
    }

    /** Deliver {@code streamUpdate} to a cache's subscribers, only those wanting {@code key} unless it is null. */
    private void dispatchStreamUpdate(Object cacheKey, String key) {
        var subscribers = cacheSubscriptions.get(cacheKey);
        if (subscribers == null) {
            return;
        }
        for (var subscriber : subscribers) {
            if (key != null && !subscriber.matches(key)) {
                continue;
            }
            try {
                subscriber.accept(streamUpdate);
            } catch (Exception e) {
                log.warn("Error dispatching {} for cache {} to session {}", streamUpdate.eventType(), cacheKey,
                        subscriber.getId(), e);
            }
        }
    }
}
