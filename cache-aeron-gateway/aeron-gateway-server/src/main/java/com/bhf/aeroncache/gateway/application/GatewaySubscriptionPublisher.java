package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.NearPatchOutcome;
import com.bhf.aeroncache.gateway.metrics.NoOpGatewayMetrics;
import com.bhf.aeroncache.models.consumer.IdentifiableConsumer;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.near.NearCache;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import com.bhf.aeroncache.services.patch.MergePatchComputer;

import java.util.ServiceLoader;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.HashSet;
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

/**
 * Fan-out subscription publisher for the gateway. Mirrors the websocket/sse subscription
 * services: many gateway client sessions map onto a single cluster subscription per cache,
 * with optional snapshot hydration. Streaming updates are pushed to each session's
 * {@link CacheUpdateEvent} consumer, which writes an Aeron frame back to that session.
 */
@Log4j2
public class GatewaySubscriptionPublisher<I extends Reusable, K extends Reusable, V extends Reusable>
        extends ObservingCacheRequestPublisher<I, K, V, String, String, String>
        implements GatewayStatusHandler, GatewaySubscriptions, NearCacheReprimer {

    /**
     * Stateless merge-patch computer resolved from the SPI implementation on the runtime classpath, used to
     * turn whole-value near-cache updates into {@code PATCH_ITEM} deltas for patch subscribers.
     */
    private static final MergePatchComputer MERGE_PATCH_COMPUTER = ServiceLoader.load(MergePatchComputer.class)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No MergePatchComputer found."));

    private final Map<String, List<KeyFilteredConsumer>> cacheSubscriptions = new ConcurrentHashMap<>();

    /**
     * Tracks the {@code (cacheId, key, mode)} combinations already subscribed to at the cluster so that
     * a shared cluster session is not subscribed multiple times for the same combination.
     */
    private final Set<String> clusterSubscriptions = ConcurrentHashMap.newKeySet();

    /**
     * A single reused update carrier. Streaming events are produced and dispatched only on the cluster
     * egress thread and consumed synchronously by each session's writer, so one instance can be populated
     * once per update and fanned out to every subscriber without allocating (see {@link GatewayStreamUpdate}).
     */
    private final GatewayStreamUpdate streamUpdate = new GatewayStreamUpdate();

    /**
     * A second reused update carrier, used only to replay the near cache's contents to a newly subscribing
     * session. Replay runs on the gateway ingress thread (inside {@link #subscribeToCache}), whereas
     * {@link #streamUpdate} is only ever touched by the cluster egress thread; giving replay its own
     * instance keeps each flyweight owned by a single thread (see {@link GatewayStreamUpdate}). It is only
     * ever handed to the subscriber's ingress {@link GatewaySessionSink}, so it is encoded by the ingress writer.
     */
    private final GatewayStreamUpdate replayUpdate = new GatewayStreamUpdate();

    /**
     * Optional local near cache. When present, whole-cache hydrating subscriptions are served from this
     * local copy instead of asking the cluster for a per-subscriber snapshot. {@code null} disables the
     * near cache (the default).
     */
    private final NearCacheManager<Object> nearCacheManager;

    /**
     * The session id used for the single internal subscription that keeps the near cache warm for a cache,
     * independent of any client sessions.
     */
    private final String nearCacheSessionId;

    /** Caches currently kept warm in the near cache (subscribed by the near cache session). */
    private final Set<String> nearWarmCaches = ConcurrentHashMap.newKeySet();

    /**
     * Per-cache near-cache priming state, keyed by cache id: tracks whether each warmed cache's initial prime
     * has completed and holds any subscribers deferred behind an in-flight prime. An entry exists for a cache
     * from the moment it starts priming (claimed by its primer, or by {@link #primeNearCache} /
     * {@link #reprimeNearCache}) until near caching for it is stopped or cleared. This is what guards a
     * concurrently cold subscriber from issuing a second (duplicate, entry-less) snapshot subscribe: only the
     * subscriber that claims the cache primes it, and the rest hydrate from the local copy once the prime lands.
     */
    private final Map<String, NearCachePriming> primingCaches = new ConcurrentHashMap<>();

    /** Metrics sink for the subscription gauges, and the domain tag they are published under. */
    private GatewayMetrics metrics = new NoOpGatewayMetrics();
    private String metricsDomain = "cache";

    public GatewaySubscriptionPublisher(CacheRequestPublisher rbPublisher) {
        this(rbPublisher, null, null);
    }

    /**
     * @param rbPublisher        the request publisher.
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the session id for the internal near cache subscription (required when
     *                           {@code nearCacheManager} is non-null).
     */
    public GatewaySubscriptionPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                        String nearCacheSessionId) {
        super(rbPublisher);
        this.nearCacheManager = nearCacheManager;
        this.nearCacheSessionId = nearCacheSessionId;
    }

    /**
     * Wire the metrics sink for this publisher's subscription gauges. Called once at startup on the main
     * thread; the initial publish registers and zeroes the gauges before the ingress agent starts.
     *
     * @param metrics the gateway metrics to publish subscription gauges to.
     * @param domain  the cache domain tag for the gauges ({@code cache} or {@code counters}).
     */
    public void setMetrics(GatewayMetrics metrics, String domain) {
        this.metrics = metrics;
        this.metricsDomain = domain;
        publishSubscriptionMetrics();
    }

    /**
     * Recompute the active subscription counts from the subscription state and publish them to the
     * metrics. Called on each client subscribe / unsubscribe / disconnect (control plane, not the hot
     * path). The internal near-cache warming session is excluded so the gauges reflect client traffic.
     * When the near cache is enabled, the dedicated near-cache gauges (warm caches, distinct subscriber
     * sessions split by whole / keyed, and distinct PATCH-mode subscriber sessions) are published in the
     * same pass.
     */
    private void publishSubscriptionMetrics() {
        long wholeCache = 0;
        long keyed = 0;
        final Set<String> subscribers = new HashSet<>();
        final Set<String> wholeSubscribers = new HashSet<>();
        final Set<String> keyedSubscribers = new HashSet<>();
        final Set<String> patchSubscribers = new HashSet<>();
        for (var consumers : cacheSubscriptions.values()) {
            for (var consumer : consumers) {
                if (Objects.equals(consumer.getId(), nearCacheSessionId)) {
                    continue;
                }
                if (consumer.keys != null && !consumer.keys.isEmpty()) {
                    keyed++;
                    keyedSubscribers.add(consumer.getId());
                } else {
                    wholeCache++;
                    wholeSubscribers.add(consumer.getId());
                }
                if (consumer.generatesPatch()) {
                    patchSubscribers.add(consumer.getId());
                }
                subscribers.add(consumer.getId());
            }
        }
        metrics.setSubscriptions(metricsDomain, wholeCache, keyed, subscribers.size());
        if (isNearCacheEnabled()) {
            metrics.setNearCache(metricsDomain, nearWarmCaches.size(), wholeSubscribers.size(), keyedSubscribers.size(),
                    patchSubscribers.size());
        }
    }

    /**
     * Whether near-cache-backed hydration is enabled on this publisher.
     *
     * @return true if a near cache is configured.
     */
    public boolean isNearCacheEnabled() {
        return nearCacheManager != null;
    }

    /**
     * Whether every one of the given caches currently holds a warm local copy, so a subscription can be
     * served from the near cache instead of the cluster. An empty cache list is not considered warm.
     *
     * @param cacheIds the caches the subscription spans.
     * @return true if the near cache is enabled and holds a local copy of every cache.
     */
    private boolean allCachesWarm(List<String> cacheIds) {
        return isNearCacheEnabled() && !cacheIds.isEmpty()
                && new LinkedHashSet<>(cacheIds).stream().allMatch(nearCacheManager::contains);
    }

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    /**
     * A subscriber consumer that only receives events for the specific keys it subscribed to. A {@code null}
     * or empty key set denotes a whole-cache subscription that receives updates for every key.
     */
    private static final class KeyFilteredConsumer implements IdentifiableConsumer<String, GatewayStreamUpdate> {
        private final String sessionId;
        private final Set<String> keys;
        private final Consumer<GatewayStreamUpdate> delegate;
        /**
         * Whether this subscriber wants near-cache-generated patch deltas: full-value updates it rides from
         * the warm local copy are turned into {@code PATCH_ITEM} merge-patch deltas (see
         * {@link #handleCacheEntryUpdated}). The initial hydration is always sent as full {@code ADD_ITEM}
         * values regardless, so the subscriber has a baseline to apply deltas onto.
         */
        private final boolean generatePatch;

        KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatePatch, Consumer<GatewayStreamUpdate> delegate) {
            this.sessionId = sessionId;
            this.keys = keys;
            this.generatePatch = generatePatch;
            this.delegate = delegate;
        }

        @Override
        public String getId() {
            return sessionId;
        }

        @Override
        public void accept(GatewayStreamUpdate streamUpdate) {
            delegate.accept(streamUpdate);
        }

        boolean matches(String key) {
            return keys == null || keys.isEmpty() || (key != null && keys.contains(key));
        }

        boolean generatesPatch() {
            return generatePatch;
        }
    }

    /**
     * The near-cache priming state for one cache: whether its initial prime snapshot has completed
     * ({@code ready}) and, until it has, the subscribers that arrived mid-prime and are waiting to be hydrated
     * from the local copy when it does. Mutations are guarded by the instance monitor so that enqueueing a
     * deferred subscriber (on the ingress thread) and draining on completion (on the egress thread) cannot
     * race: a subscriber is either enqueued before the drain and replayed by it, or it observes {@code ready}
     * and replays itself.
     */
    private static final class NearCachePriming {
        private volatile boolean ready;
        private final List<DeferredHydration> pending = new ArrayList<>();
    }

    /**
     * A whole-cache FULL subscriber that arrived while a cache was still priming and is waiting to be hydrated
     * from the local copy once the prime completes. It already rides the shared cluster subscription for live
     * updates; this records what is needed to replay the initial snapshot to it (or to fail it if the prime
     * does not complete).
     */
    private static final class DeferredHydration {
        private final String cacheId;
        private final Set<String> keys;
        private final String requestId;
        private final Consumer<GatewayStreamUpdate> consumer;
        private final Consumer<Void> failureHandler;

        DeferredHydration(String cacheId, String requestId, Consumer<GatewayStreamUpdate> consumer,
                          Consumer<Void> failureHandler) {
            this.cacheId = cacheId;
            // Deferral only ever happens for whole-cache FULL subscriptions, so the whole cache is replayed.
            this.keys = null;
            this.requestId = requestId;
            this.consumer = consumer;
            this.failureHandler = failureHandler;
        }
    }

    @Override
    public void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                                 List<String> cacheIds, String sessionId, String requestId, boolean sendSnapshot) {
        subscribeToCache(cluster, ingress, egress, cacheIds, null, SubscriptionMode.FULL, sessionId, requestId, sendSnapshot);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Called on the gateway ingress agent thread. Anything invoked synchronously from here (near-cache replays,
     * the ack when nothing is sent to the cluster) goes to the {@code ingress} sink; everything invoked later from
     * a cluster callback (live updates, snapshots, the confirmed ack, failures, deferred replays) goes to the
     * {@code egress} sink.
     */
    @Override
    public void subscribeToCache(AeronCache cluster, GatewaySessionSink ingress, GatewaySessionSink egress,
                                 List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                                 String requestId, boolean sendSnapshot) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;
        var subscriptionFailureHandler = egress.failure();
        var consumer = egress.updates();

        // Near-cache-backed serving applies to client subscriptions, whole-cache or key-based, in FULL or
        // PATCH mode, whether or not they hydrate; the internal near cache session itself always takes the
        // plain path. Serving a
        // subscription from the near cache requires the cache to already be warm (the one exception, below, is
        // a cold whole-cache FULL subscription, which warms it): a key snapshot carries only the requested keys
        // and a PATCH subscription has no full baseline to diff against, so neither can warm a full local copy.
        // PATCH mode on a warm cache is served by generating merge-patch deltas locally from the warm copy
        // (see handleCacheEntryUpdated); PATCH on a cold cache takes the plain cluster path.
        boolean wholeCache = (keys == null);
        boolean nearEligible = isNearCacheEnabled() && sendSnapshot && !sessionId.equals(nearCacheSessionId);

        if (!nearEligible) {
            // A non-hydrating subscriber (whole-cache or keyed, FULL or PATCH) on an already-warm cache can ride
            // the near cache session's existing whole-cache cluster subscription - which already delivers every
            // key's live updates - instead of opening a redundant per-subscriber cluster subscription. It receives
            // no snapshot replay (it did not ask to hydrate), only live updates filtered to its keys. For a PATCH
            // subscriber those updates are turned into merge-patch deltas computed from the warm copy (see
            // handleCacheEntryUpdated). That is the same stream the cluster would send such a subscriber: the
            // cluster gives a non-hydrating PATCH subscriber no snapshot either, and emits a delta per update off
            // the cache's own prior value (a full ADD_ITEM only on a genuine first insert) - which the warm copy
            // mirrors exactly - so riding locally is equivalent, with no per-subscriber baseline on either path.
            if (isNearCacheEnabled() && !sessionId.equals(nearCacheSessionId) && allCachesWarm(cacheIds)) {
                boolean generatePatch = (effectiveMode == SubscriptionMode.PATCH);
                doSubscribe(cluster, subscriptionFailureHandler, ingress.ack(), egress.ack(), cacheIds, keys, effectiveMode,
                        sessionId, requestId, false, false, generatePatch, consumer);
                // Count the cluster subscribe avoided, per cache, mirroring the hydration-served hit signal.
                new LinkedHashSet<>(cacheIds).forEach(c -> metrics.onNearSubscriptionServed(metricsDomain, !wholeCache));
                return;
            }
            doSubscribe(cluster, subscriptionFailureHandler, ingress.ack(), egress.ack(), cacheIds, keys, effectiveMode,
                    sessionId, requestId, true, sendSnapshot, false, consumer);
            return;
        }

        // Only the first (cold) subscriber to a cache ever requests a cluster snapshot; a second snapshot
        // subscribe on the shared cluster session returns DUPLICATE_SUBSCRIPTION carrying no entries, so a
        // concurrently cold subscriber must never issue one. Each cache is classified and served on its own
        // near-cache priming state: a cache whose prime has completed (ready) is hydrated from the local copy
        // without touching the cluster; a cache whose prime is still in flight (priming) rides the shared
        // subscription now and is hydrated from the local copy when that prime completes; a genuinely cold
        // cache atomically elects this subscriber as its single primer.
        var distinctCaches = new LinkedHashSet<>(cacheIds);
        var keysByCache = groupKeysByCache(cacheIds, keys);

        if (!(wholeCache && effectiveMode == SubscriptionMode.FULL)) {
            // Key-based or PATCH hydrating subscription. It can be served locally only from a cache whose full
            // copy is ready; a cache that is cold or still priming has no complete local copy to replay the
            // requested keys or a PATCH baseline from, so it takes the plain cluster path - which hydrates the
            // requested keys directly and, being a different (cacheId, key, mode) combination than the
            // whole-cache prime, is not a duplicate. A whole-cache FULL subscription or an explicit prime warms
            // the cache, after which later key/PATCH subscriptions are served locally.
            if (distinctCaches.stream().allMatch(this::nearCacheReady)) {
                boolean generatePatch = (effectiveMode == SubscriptionMode.PATCH);
                doSubscribe(cluster, subscriptionFailureHandler, ingress.ack(), egress.ack(), cacheIds, keys, effectiveMode,
                        sessionId, requestId, false, false, generatePatch, consumer);
                for (var cacheId : distinctCaches) {
                    replayNearCache(cacheId, keysByCache.get(cacheId), requestId, replayUpdate, ingress.updates());
                    metrics.onNearCacheHydrationServed(metricsDomain, !wholeCache);
                }
            } else {
                doSubscribe(cluster, subscriptionFailureHandler, ingress.ack(), egress.ack(), cacheIds, keys, effectiveMode,
                        sessionId, requestId, true, sendSnapshot, false, consumer);
            }
            return;
        }

        // Whole-cache FULL hydrating subscription: classify each cache as ready, priming or cold. Discovering a
        // priming cache and claiming a cold one are a single atomic putIfAbsent, so among concurrent subscribers
        // to a cold cache exactly one becomes its primer and the rest defer behind that primer's snapshot.
        List<String> readyCaches = new ArrayList<>();
        List<String> coldCaches = new ArrayList<>();
        List<String> deferredCaches = new ArrayList<>();
        List<NearCachePriming> deferredStates = new ArrayList<>();
        for (var cacheId : distinctCaches) {
            NearCachePriming existing = primingCaches.get(cacheId);
            if (existing != null && existing.ready) {
                readyCaches.add(cacheId);
                continue;
            }
            NearCachePriming claimed = primingCaches.putIfAbsent(cacheId, new NearCachePriming());
            if (claimed == null) {
                coldCaches.add(cacheId);
            } else if (claimed.ready) {
                // The prime completed between our get and our putIfAbsent - serve it from the ready copy.
                readyCaches.add(cacheId);
            } else {
                deferredCaches.add(cacheId);
                deferredStates.add(claimed);
            }
        }

        // The subscribe is acked once. When this subscriber primes a cold cache the ack follows that cluster
        // subscribe's confirmation on the egress thread (as on the plain cold path); otherwise it fires on this
        // ingress thread as soon as the ridden subscriptions are registered.
        Runnable onceAck = runOnce(ingress.ack());
        Runnable rideAck = coldCaches.isEmpty() ? onceAck : () -> { };

        // Ready caches: ride the shared subscription and hydrate from the ready local copy now. This runs on
        // the gateway ingress thread, so replay uses the ingress-owned replayUpdate flyweight and ingress sink.
        if (!readyCaches.isEmpty()) {
            doSubscribe(cluster, subscriptionFailureHandler, rideAck, () -> { }, readyCaches, null, SubscriptionMode.FULL,
                    sessionId, requestId, false, false, false, consumer);
            for (var cacheId : readyCaches) {
                replayNearCache(cacheId, null, requestId, replayUpdate, ingress.updates());
                metrics.onNearCacheHydrationServed(metricsDomain, false);
            }
        }

        // Priming caches: ride the shared subscription for live updates now and queue a one-off hydration replay,
        // fired from the local copy when the in-flight prime completes. The check-and-enqueue is serialized with
        // that completion on the cache's priming monitor, so a prime completing concurrently cannot drop this
        // subscriber: it is either enqueued before the drain, or it sees the cache already ready and replays now
        // (on the ingress thread, so via replayUpdate and the ingress sink). A deferred replay drained later by the
        // prime's completion runs on the egress thread, so it is queued with the egress sink.
        if (!deferredCaches.isEmpty()) {
            doSubscribe(cluster, subscriptionFailureHandler, rideAck, () -> { }, deferredCaches, null, SubscriptionMode.FULL,
                    sessionId, requestId, false, false, false, consumer);
            for (int i = 0; i < deferredCaches.size(); i++) {
                var cacheId = deferredCaches.get(i);
                var state = deferredStates.get(i);
                boolean replayNow;
                synchronized (state) {
                    if (state.ready) {
                        replayNow = true;
                    } else {
                        state.pending.add(new DeferredHydration(cacheId, requestId, consumer, subscriptionFailureHandler));
                        replayNow = false;
                    }
                }
                if (replayNow) {
                    replayNearCache(cacheId, null, requestId, replayUpdate, ingress.updates());
                    metrics.onNearCacheHydrationServed(metricsDomain, false);
                }
            }
        }

        // Cold caches: this subscriber is their single primer. Hydrate it from the cluster snapshot while teeing
        // the snapshot into the near cache to warm it, register the internal near cache session so the local copy
        // stays pinned after this client leaves, and on the snapshot's end-of-batch flip each primed cache to
        // ready and replay it to any deferred subscribers - or roll the prime back if it did not succeed, so the
        // cache is not left looking warm with no data.
        if (!coldCaches.isEmpty()) {
            Consumer<GatewayStreamUpdate> teeConsumer = update -> {
                nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.key(), update.value());
                consumer.accept(update);
            };
            Consumer<Boolean> onPrimeComplete = succeeded -> {
                for (var cacheId : coldCaches) {
                    if (succeeded) {
                        markReadyAndDrain(cacheId);
                    } else {
                        rollbackPriming(cacheId);
                    }
                }
            };
            doSubscribe(cluster, subscriptionFailureHandler, onceAck, egress.ack(), coldCaches, null, SubscriptionMode.FULL,
                    sessionId, requestId, true, true, false, teeConsumer, onPrimeComplete);
            boolean warmed = false;
            for (var cacheId : coldCaches) {
                if (nearWarmCaches.add(cacheId)) {
                    registerNearCacheSession(cluster, cacheId);
                    warmed = true;
                }
            }
            // doSubscribe above published the gauges before these caches were added to the warm set, so
            // republish to pick up the new warm count.
            if (warmed) {
                publishSubscriptionMetrics();
            }
        }
    }

    /**
     * Register the internal near cache session as a (non-snapshot) subscriber to a cache, so the shared
     * cluster subscription and the local copy survive client churn until near caching is explicitly
     * stopped. The local copy's initial contents are warmed by the triggering client's teed snapshot; the
     * near cache session only needs to keep receiving live updates, so it never requests its own snapshot.
     *
     * @param cluster The cluster to use.
     * @param cacheId The cache to keep warm.
     */
    private void registerNearCacheSession(AeronCache cluster, String cacheId) {
        log.info("Registering near cache session for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<GatewayStreamUpdate> nearConsumer = update ->
                nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.key(), update.value());
        doSubscribe(cluster, v -> {}, () -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
                nearCacheSessionId, requestId, true, false, false, nearConsumer);
    }

    /**
     * Prime the near cache for a cache up front, before any hydrating client subscription arrives, so that
     * the first such subscription rides the already-warm local copy instead of triggering a cold
     * per-subscriber cluster snapshot.
     *
     * <p>This registers the internal near cache session as the first (cold) subscriber and, unlike
     * {@link #registerNearCacheSession(AeronCache, String)} (which rides a client's teed snapshot), requests
     * the snapshot itself since there is no client to tee one from. The snapshot populates the local copy
     * asynchronously, after which the session keeps receiving live updates to stay warm until near caching
     * is stopped. A cache that is already warm (primed earlier or warmed by a client subscription) is left
     * untouched; the warm-set guard also prevents a second snapshot subscribe, which the shared cluster
     * session rejects as a {@code DUPLICATE_SUBSCRIPTION} carrying no entries.
     *
     * @param cluster the cluster to use.
     * @param cacheId the cache to prime.
     * @return true if priming was started, false if the cache was already warm or the near cache is disabled.
     */
    public boolean primeNearCache(AeronCache cluster, String cacheId) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        if (!nearWarmCaches.add(cacheId)) {
            return false;
        }
        primingCaches.putIfAbsent(cacheId, new NearCachePriming());
        log.info("Priming near cache for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<GatewayStreamUpdate> nearConsumer = update ->
                nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.key(), update.value());
        doSubscribe(cluster, v -> {}, () -> {}, () -> {}, List.of(cacheId), null,
                SubscriptionMode.FULL, nearCacheSessionId, requestId, true, true, false, nearConsumer,
                succeeded -> {
                    if (succeeded) {
                        markReadyAndDrain(cacheId);
                    } else {
                        rollbackPriming(cacheId);
                    }
                });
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
        primingCaches.clear();
        clusterSubscriptions.clear();
        cacheSubscriptions.clear();
        publishSubscriptionMetrics();
    }

    @Override
    public boolean reprimeNearCache(AeronCache cluster, String cacheId, Runnable onComplete) {
        if (!isNearCacheEnabled()) {
            return false;
        }
        if (!nearWarmCaches.add(cacheId)) {
            // Already warm (e.g. re-primed twice); nothing to hydrate, so report completion immediately.
            onComplete.run();
            return true;
        }
        primingCaches.putIfAbsent(cacheId, new NearCachePriming());
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<GatewayStreamUpdate> nearConsumer = update ->
                nearCacheManager.handleCacheUpdate(update.cacheId(), update.eventType(), update.key(), update.value());
        doSubscribe(cluster, v -> {}, () -> {}, () -> {}, List.of(cacheId), null,
                SubscriptionMode.FULL, nearCacheSessionId, requestId, true, true, false, nearConsumer,
                succeeded -> {
                    if (succeeded) {
                        markReadyAndDrain(cacheId);
                    } else {
                        rollbackPriming(cacheId);
                    }
                    onComplete.run();
                });
        return true;
    }

    /**
     * Replay the current contents of a near-cached cache to a subscriber as {@code ADD_ITEM} events,
     * hydrating it from the local copy. A key-filtered subscriber receives only the keys it asked for; a
     * whole-cache subscriber (empty or {@code null} key set) receives every key.
     *
     * <p>The caller passes the update carrier owned by the thread it runs on, since {@link GatewayStreamUpdate}
     * flyweights are single-thread-owned: a ride-warm replay on the ingress thread passes {@link #replayUpdate},
     * while a deferred replay fired from a prime's end-of-batch on the egress thread passes {@link #streamUpdate}.
     *
     * @param cacheId   The cache to replay.
     * @param keys      The keys to replay, or {@code null}/empty to replay the whole cache.
     * @param requestId The request ID to stamp the replayed events with.
     * @param carrier   The update flyweight owned by the calling thread to populate and fan out.
     * @param consumer  The subscriber to hydrate.
     */
    private void replayNearCache(String cacheId, Set<String> keys, String requestId, GatewayStreamUpdate carrier,
                                 Consumer<GatewayStreamUpdate> consumer) {
        NearCache<String, Object> nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        boolean allKeys = (keys == null || keys.isEmpty());
        nearCache.snapshot().forEach((key, value) -> {
            if (allKeys || keys.contains(key)) {
                carrier.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId);
                consumer.accept(carrier);
            }
        });
    }

    /**
     * Whether a cache's near-cache prime has completed, so a hydrating subscriber can be served the whole local
     * copy. A cache that is cold or still priming is not ready: its local copy is absent or only partially
     * populated, so serving from it would under-hydrate the subscriber.
     *
     * @param cacheId the cache to check.
     * @return true if the cache has a completed prime.
     */
    private boolean nearCacheReady(String cacheId) {
        NearCachePriming state = primingCaches.get(cacheId);
        return state != null && state.ready;
    }

    /**
     * Flip a priming cache to ready and hydrate any subscribers that deferred behind the in-flight prime,
     * replaying the now-complete local copy to each. The flip and the capture of the waiting subscribers are
     * done under the cache's priming monitor so they cannot race a concurrent deferral; the replays run outside
     * the monitor since they only read the local copy. Invoked from the primer's snapshot end-of-batch, on the
     * egress thread, so replay uses the egress-owned {@link #streamUpdate} flyweight.
     *
     * @param cacheId the cache whose prime has completed.
     */
    private void markReadyAndDrain(String cacheId) {
        NearCachePriming state = primingCaches.get(cacheId);
        if (state == null) {
            return;
        }
        List<DeferredHydration> toReplay;
        synchronized (state) {
            state.ready = true;
            toReplay = new ArrayList<>(state.pending);
            state.pending.clear();
        }
        for (var deferred : toReplay) {
            try {
                replayNearCache(deferred.cacheId, deferred.keys, deferred.requestId, streamUpdate, deferred.consumer);
                metrics.onNearCacheHydrationServed(metricsDomain, false);
            } catch (Exception e) {
                // One deferred subscriber failing to hydrate (e.g. its session closed mid-prime) must not
                // stop the rest being drained, nor escape onto the egress thread.
                log.warn("Error hydrating deferred subscriber for cacheId {}", deferred.cacheId, e);
            }
        }
    }

    /**
     * Roll back a prime that did not complete successfully: drop the cache's priming state, warm marker and
     * local copy so the next hydrating subscriber re-primes it cleanly rather than riding an empty copy as if it
     * were warm, and fail any subscribers that deferred behind the prime so they can re-subscribe. A cluster
     * snapshot that comes back as a duplicate (entry-less) or an outright failure both land here.
     *
     * @param cacheId the cache whose prime did not complete.
     */
    private void rollbackPriming(String cacheId) {
        NearCachePriming state = primingCaches.remove(cacheId);
        boolean wasWarm = nearWarmCaches.remove(cacheId);
        if (nearCacheManager != null) {
            nearCacheManager.remove(cacheId);
        }
        if (wasWarm && isNearCacheEnabled()) {
            publishSubscriptionMetrics();
        }
        if (state == null) {
            return;
        }
        List<DeferredHydration> toFail;
        synchronized (state) {
            toFail = new ArrayList<>(state.pending);
            state.pending.clear();
        }
        for (var deferred : toFail) {
            if (deferred.failureHandler != null) {
                deferred.failureHandler.accept(null);
            }
        }
    }

    /**
     * Wrap a runnable so it runs at most once however many times the returned runnable is invoked. Used to ack
     * a subscribe exactly once when it is served from more than one per-cache path.
     *
     * @param delegate the runnable to run once.
     * @return a run-once view of {@code delegate}.
     */
    private static Runnable runOnce(Runnable delegate) {
        var done = new AtomicBoolean(false);
        return () -> {
            if (done.compareAndSet(false, true)) {
                delegate.run();
            }
        };
    }

    /**
     * List the caches currently kept warm in the near cache.
     *
     * @return a snapshot of the warm cache IDs.
     */
    public Set<String> warmNearCaches() {
        return Set.copyOf(nearWarmCaches);
    }

    /**
     * The number of items held locally for a near-cached cache.
     *
     * @param cacheId the cache to query.
     * @return the local item count, or 0 if the cache is not warm.
     */
    public int nearCacheItemCount(String cacheId) {
        if (nearCacheManager == null) {
            return 0;
        }
        var nearCache = nearCacheManager.get(cacheId);
        return nearCache == null ? 0 : nearCache.size();
    }

    /**
     * Stop near caching a cache: drop the internal near cache subscription (so the local copy stops being
     * updated and, if no client sessions remain, the cluster subscription is released) and remove the local
     * copy. Active client subscriptions are not affected.
     *
     * @param cluster the cluster to use.
     * @param cacheId the cache to stop near caching.
     * @return true if a local near cache copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        nearWarmCaches.remove(cacheId);
        primingCaches.remove(cacheId);
        var requestId = UUID.randomUUID().toString();
        unsubscribeSession(cluster, requestId, nearCacheSessionId, cacheId);
        return nearCacheManager != null && nearCacheManager.remove(cacheId);
    }

    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable immediateAck,
                             Runnable confirmedAck, List<String> cacheIds, List<String> keys, SubscriptionMode mode,
                             String sessionId, String requestId, boolean clusterSubscribe, boolean sendSnapshot,
                             boolean generatePatch, Consumer<GatewayStreamUpdate> consumer) {
        doSubscribe(cluster, subscriptionFailureHandler, immediateAck, confirmedAck, cacheIds, keys, mode, sessionId,
                requestId, clusterSubscribe, sendSnapshot, generatePatch, consumer, succeeded -> {});
    }

    /**
     * As {@link #doSubscribe}, additionally invoking {@code onSnapshotComplete} exactly once when the cluster
     * subscription's hydration snapshot has terminated: its argument is {@code true} when a snapshot fully landed
     * (its end-of-batch marker on a successful subscribe) and {@code false} when it terminated without one (a
     * failed or duplicate, entry-less subscribe). Used by the priming paths to flip a cache to ready and drain
     * deferred subscribers, or to roll a prime back when it did not actually hydrate.
     *
     * <p>The subscribe is acked exactly once, on one of two threads: {@code immediateAck} runs on the calling
     * thread when nothing is sent to the cluster, and {@code confirmedAck} runs on the cluster egress thread when
     * a sent cluster subscribe is confirmed. {@code consumer} and {@code subscriptionFailureHandler} are only ever
     * invoked on the egress thread.
     */
    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable immediateAck,
                             Runnable confirmedAck, List<String> cacheIds, List<String> keys, SubscriptionMode mode,
                             String sessionId, String requestId, boolean clusterSubscribe, boolean sendSnapshot,
                             boolean generatePatch, Consumer<GatewayStreamUpdate> consumer,
                             Consumer<Boolean> onSnapshotComplete) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;

        // Group the requested keys per cache; an empty key set denotes a whole-cache subscription.
        Map<String, Set<String>> keysByCache = groupKeysByCache(cacheIds, keys);

        // Work out which (cacheId, key, mode) combinations the shared cluster session must subscribe to. When
        // riding an already-warm cache ({@code clusterSubscribe == false}) nothing is sent to the cluster: the
        // near cache session's existing whole-cache subscription already delivers the live updates, so we only
        // register the local per-session consumer below.
        List<String> subscribeCacheIds = new ArrayList<>();
        List<String> subscribeKeys = new ArrayList<>();
        List<SubscriptionMode> subscribeModes = new ArrayList<>();
        if (clusterSubscribe) {
            keysByCache.forEach((cacheId, keySet) -> {
                if (keySet.isEmpty()) {
                    boolean isNew = clusterSubscriptions.add(clusterSubscriptionKey(cacheId, null, effectiveMode));
                    if (sendSnapshot || isNew) {
                        subscribeCacheIds.add(cacheId);
                        subscribeKeys.add(null);
                        subscribeModes.add(effectiveMode);
                    }
                } else {
                    for (var key : keySet) {
                        boolean isNew = clusterSubscriptions.add(clusterSubscriptionKey(cacheId, key, effectiveMode));
                        if (sendSnapshot || isNew) {
                            subscribeCacheIds.add(cacheId);
                            subscribeKeys.add(key);
                            subscribeModes.add(effectiveMode);
                        }
                    }
                }
            });
        }

        if (!subscribeCacheIds.isEmpty()) {
            log.info("Sending request to cluster to subscribe to caches {}, keys {}, mode {}", subscribeCacheIds, subscribeKeys, effectiveMode);
            sendCacheSubscriptionRequest(cluster, requestId, subscribeCacheIds, subscribeKeys, subscribeModes, sendSnapshot, subscriptionFailureHandler, confirmedAck, consumer, onSnapshotComplete);
        }

        // Register a per-session consumer for each cache, carrying the key set it wants to receive.
        keysByCache.forEach((cacheId, keySet) -> {
            var currentSubscribers = cacheSubscriptions.computeIfAbsent(cacheId, x -> new CopyOnWriteArrayList<>());
            log.info("Adding subscription for cache {}, keys {}, send snapshot {} client session {}", cacheId, keySet, sendSnapshot, sessionId);
            currentSubscribers.add(new KeyFilteredConsumer(sessionId, keySet.isEmpty() ? null : new LinkedHashSet<>(keySet), generatePatch, consumer));
        });

        // Nothing was sent to the cluster - either every requested subscription was already live, or we are
        // riding a warm cache locally - so the subscription is confirmed immediately. When a cluster request
        // was sent, the ack is fired from its confirmation callback instead.
        if (subscribeCacheIds.isEmpty()) {
            immediateAck.run();
            // Nothing was sent to the cluster, so there is no snapshot to wait on: the local copy this
            // subscription rides (if any) is already complete, so report completion as a success.
            onSnapshotComplete.accept(true);
        }

        publishSubscriptionMetrics();
    }

    /**
     * Group the requested keys per cache. An entry maps a cache id to the set of keys the subscriber asked
     * for in that cache; an empty set denotes a whole-cache subscription (every key).
     *
     * @param cacheIds the caches subscribed to (parallel to {@code keys}).
     * @param keys     the keys parallel to {@code cacheIds}; a {@code null} entry (or {@code null} list) is a
     *                 whole-cache subscription for that cache.
     * @return the keys grouped by cache id, in encounter order.
     */
    private static Map<String, Set<String>> groupKeysByCache(List<String> cacheIds, List<String> keys) {
        Map<String, Set<String>> keysByCache = new LinkedHashMap<>();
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
                                              Consumer<GatewayStreamUpdate> streamingEventConsumer, Consumer<Boolean> onSnapshotComplete) {
        // The whole subscribe is one atomic cluster command, so the first confirmed result means every
        // requested subscription in the batch is live. Ack exactly once for the request.
        var acked = new java.util.concurrent.atomic.AtomicBoolean(false);
        // The snapshot may arrive in several batches; fire onSnapshotComplete exactly once, on the terminal
        // result - the end-of-batch marker for a successful snapshot, or any non-success (no further batches).
        var completed = new java.util.concurrent.atomic.AtomicBoolean(false);
        sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, subscriptionResult -> {
            if (subscriptionResult.getStatus() != CacheOperationStatus.SUCCESS) {
                var errorMsg = "Couldn't subscribe to cache " + cacheId + ", status=" + subscriptionResult.getStatus();
                log.warn(errorMsg);

                if (subscriptionResult.getStatus() != CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                    log.warn("Calling subscription failure handler to close gateway session");
                    subscriptionFailureHandler.accept(null);
                } else {
                    log.warn("Not calling subscription failure handler");
                }
            }

            var status = subscriptionResult.getStatus();
            if ((status == CacheOperationStatus.SUCCESS || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION)
                    && acked.compareAndSet(false, true)) {
                subscriptionAckHandler.run();
            }

            if (subscriptionResult.getEntries() != null && !subscriptionResult.getEntries().isEmpty()) {
                var snapshotCacheId = subscriptionResult.getCacheId().toString();
                subscriptionResult.getEntries().forEach((k, v) -> {
                    var ik = String.valueOf(k.value());
                    var iv = (v.value());
                    streamUpdate.set(snapshotCacheId, CacheUpdateEvent.EventType.ADD_ITEM, ik, iv, requestId);
                    streamingEventConsumer.accept(streamUpdate);
                });
            }

            boolean terminal = (status == CacheOperationStatus.SUCCESS) ? subscriptionResult.isEob() : true;
            if (terminal && completed.compareAndSet(false, true)) {
                // A successful end-of-batch means the snapshot fully landed; any other terminal status (a
                // failure, or a duplicate that carries no entries) means it did not.
                onSnapshotComplete.accept(status == CacheOperationStatus.SUCCESS);
            }
        });
    }

    private void sendCacheUnsubscribeRequest(AeronCache cluster, String requestId, String cacheId) {
        sendCacheUnsubscribe(requestId, cacheId, unsubscribeResult -> {
            if (unsubscribeResult.getStatus() != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't unsubscribe from cache {}, request ID {}", cacheId, requestId);
            } else {
                var subscriptions = cacheSubscriptions.remove(cacheId);
                if (subscriptions != null) {
                    log.info("Removed {} subscriptions to cacheId {}", subscriptions.size(), cacheId);
                }
                clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
            }
        });
    }

    @Override
    public void handleClosed(AeronCache cluster, String requestId, String sessionId) {
        cacheSubscriptions.forEach((cacheId, consumers) -> {
            var removed = consumers.removeIf(p -> p.getId().equals(sessionId));
            if (removed) {
                log.info("Removed gateway session ID: {} subscription to cacheId: {}", sessionId, cacheId);
                if (consumers.isEmpty()) {
                    log.info("Removed last gateway client subscription on cacheId: {}", cacheId);
                    sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
                    cacheSubscriptions.remove(cacheId);
                    clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
                }
            }
        });
        publishSubscriptionMetrics();
    }

    /**
     * Remove a single session's subscription to a single cache in response to an
     * explicit unsubscribe request. If this was the last subscriber to the cache,
     * a cluster side unsubscribe is sent.
     *
     * @param cluster   The cluster to use.
     * @param requestId The request ID.
     * @param sessionId The gateway client session ID.
     * @param cacheId   The cache to unsubscribe from.
     */
    public void unsubscribeSession(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        var consumers = cacheSubscriptions.get(cacheId);
        if (consumers == null) {
            return;
        }
        var removed = consumers.removeIf(p -> p.getId().equals(sessionId));
        if (removed && consumers.isEmpty()) {
            log.info("Removed last gateway client subscription on cacheId: {} via explicit unsubscribe", cacheId);
            sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
            cacheSubscriptions.remove(cacheId);
            clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
        }
        if (removed) {
            publishSubscriptionMetrics();
        }
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> clearCacheResult) {
        // Fire the request/response command callback (drives the gateway command response) before
        // dispatching streaming events to subscribers.
        super.handleCacheCleared(clearCacheResult);
        var subscribers = cacheSubscriptions.get(clearCacheResult.getCacheId().value());
        if (subscribers != null) {
            var cacheId = String.valueOf(clearCacheResult.getCacheId());
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, clearCacheResult.getRequestId());
            subscribers.forEach(c -> {
                try {
                    c.accept(streamUpdate);
                } catch (Exception e) {
                    log.warn("Error dispatching clear cache event", e);
                }
            });
        }
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> deleteCacheResult) {
        // Fire the request/response command callback (drives the gateway command response) before
        // dispatching streaming events to subscribers.
        super.handleCacheDeleted(deleteCacheResult);
        // A deleted cache is no longer warm; the near cache copy is dropped by handleCacheUpdate.
        primingCaches.remove(String.valueOf(deleteCacheResult.getCacheId().value()));
        if (nearWarmCaches.remove(String.valueOf(deleteCacheResult.getCacheId().value())) && isNearCacheEnabled()) {
            publishSubscriptionMetrics();
        }
        var subscribers = cacheSubscriptions.get(deleteCacheResult.getCacheId().value());
        if (subscribers != null) {
            var cacheId = String.valueOf(deleteCacheResult.getCacheId());
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.DELETE_CACHE, null, null, deleteCacheResult.getRequestId());
            subscribers.forEach(c -> {
                try {
                    c.accept(streamUpdate);
                } catch (Exception e) {
                    log.warn("Error dispatching delete cache event", e);
                }
            });
        }
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult) {
        // Fire the request/response command callback (drives the gateway command response) before
        // dispatching streaming events to subscribers.
        super.handleCacheEntryRemoved(removeCacheEntryResult);
        var subscribers = cacheSubscriptions.get(removeCacheEntryResult.getCacheId().value());
        if (subscribers != null) {
            var cacheId = String.valueOf(removeCacheEntryResult.getCacheId());
            var key = removeCacheEntryResult.getKey().value().toString();
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.REMOVE_ITEM, key, null, removeCacheEntryResult.getRequestId());
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(streamUpdate);
                } catch (Exception e) {
                    log.warn("Error dispatching remove entry event", e);
                }
            });
        }
    }

    @Override
    public void handleCacheEntryUpdated(CacheEntryUpdateResult<I, K, V> cacheEntryUpdateResult) {
        var subscribers = cacheSubscriptions.get(cacheEntryUpdateResult.getCacheId().value());
        if (subscribers != null) {
            var cacheId = String.valueOf(cacheEntryUpdateResult.getCacheId());
            boolean fromClusterPatch = cacheEntryUpdateResult.isPatch();
            var eventType = fromClusterPatch ? CacheUpdateEvent.EventType.PATCH_ITEM : CacheUpdateEvent.EventType.ADD_ITEM;
            var key = cacheEntryUpdateResult.getKey().value().toString();
            var value = cacheEntryUpdateResult.getValue().value();
            var requestId = cacheEntryUpdateResult.getRequestId();

            // For near-cache-generated patch subscribers, capture the warm copy's current (pre-update) value
            // BEFORE the internal near cache session consumer (iterated below) overwrites it, so the delta is
            // computed old -> new. Only a full (non-cluster-patch) JSON string update can be turned into a delta;
            // the capture is two map reads and no allocation, so the common no-patch-subscriber case stays on
            // the zero-allocation egress path.
            String previousJson = null;
            if (!fromClusterPatch && nearCacheManager != null && value instanceof String) {
                var nearCache = nearCacheManager.get(cacheId);
                var previous = (nearCache != null) ? nearCache.get(key) : null;
                previousJson = (previous instanceof String s) ? s : null;
            }
            final String prevJson = previousJson;
            final String newJson = (value instanceof String s) ? s : null;

            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    if (c.generatesPatch() && !fromClusterPatch && newJson != null) {
                        emitNearPatch(c, cacheId, key, prevJson, newJson, requestId);
                    } else {
                        streamUpdate.set(cacheId, eventType, key, value, requestId);
                        c.accept(streamUpdate);
                    }
                } catch (Exception e) {
                    log.warn("Error dispatching entry update event", e);
                }
            });
        }
    }

    /**
     * Emit a near-cache-generated update to a patch subscriber via the egress-owned {@link #streamUpdate}
     * flyweight: a merge-patch {@code PATCH_ITEM} delta when the warm copy already held a value for the key,
     * or a full {@code ADD_ITEM} value otherwise - either because a first-seen key had nothing to diff against
     * (baseline), or because a valid patch could not be built from the two values (fallback). Only a delta
     * that comes out empty (no effective change) is dropped; a patch-generation failure must still deliver the
     * whole value, or the subscriber would silently retain stale state. Runs on the egress thread alongside the
     * rest of {@link #handleCacheEntryUpdated}, so reusing the egress flyweight per subscriber is safe.
     *
     * @param c         the patch subscriber.
     * @param cacheId   the cache id.
     * @param key       the item key.
     * @param prevJson  the warm copy's pre-update value, or {@code null} if the key was not held.
     * @param newJson   the new whole value.
     * @param requestId the request id to stamp the event with.
     */
    private void emitNearPatch(KeyFilteredConsumer c, String cacheId, String key, String prevJson, String newJson,
                               String requestId) {
        if (prevJson == null) {
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId);
            c.accept(streamUpdate);
            metrics.onNearPatch(metricsDomain, NearPatchOutcome.BASELINE);
            return;
        }
        var result = MERGE_PATCH_COMPUTER.computeMergePatch(prevJson, newJson);
        if (result.isDelta()) {
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.PATCH_ITEM, key, result.delta(), requestId);
            c.accept(streamUpdate);
            metrics.onNearPatch(metricsDomain, NearPatchOutcome.DELTA);
        } else if (result.isFailed()) {
            // Could not build a valid patch - send the whole value so the subscriber does not go stale.
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId);
            c.accept(streamUpdate);
            metrics.onNearPatch(metricsDomain, NearPatchOutcome.FULL_FALLBACK);
        } else {
            metrics.onNearPatch(metricsDomain, NearPatchOutcome.SUPPRESSED);
        }
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        super.handleCounterIncremented(result);
        dispatchCounterEvent(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        super.handleCounterDecremented(result);
        dispatchCounterEvent(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        super.handleCounterSet(result);
        dispatchCounterEvent(result.getCacheId(), result.getKey(), result.getCounterValue(), result.getRequestId());
    }

    private void dispatchCounterEvent(I cacheIdReusable, K keyReusable, Object counterValue, String requestId) {
        var subscribers = cacheSubscriptions.get(cacheIdReusable.value());
        if (subscribers != null) {
            var cacheId = String.valueOf(cacheIdReusable);
            var key = keyReusable.value().toString();
            streamUpdate.set(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, counterValue, requestId);
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(streamUpdate);
                } catch (Exception e) {
                    log.warn("Error dispatching counter event", e);
                }
            });
        }
    }
}
