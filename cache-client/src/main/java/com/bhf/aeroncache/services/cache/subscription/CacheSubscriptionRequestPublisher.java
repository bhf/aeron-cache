package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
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
import com.bhf.aeroncache.metrics.WebGatewayMetrics;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.ObservingCacheRequestPublisher;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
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
import java.util.function.Consumer;

/**
 * Transport-agnostic publisher that subscribes client sessions to cache update events and fans the
 * resulting streaming events out to the registered per-session consumers.
 *
 * <p>This holds the shared subscription machinery used by every streaming consumer of the cache: the
 * WebSocket and SSE interfaces and the HTTP near cache. Transport-specific concerns (for example
 * closing a WebSocket on failure) are layered on by thin subclasses that translate their lifecycle
 * callbacks into {@link #removeSession(AeronCache, String, String)} / {@link #unsubscribeSession}
 * calls; the HTTP near cache uses this class directly.
 *
 * <p>A shared cluster session is only subscribed once per {@code (cacheId, key, mode)} combination;
 * multiple client sessions interested in the same cache share that single cluster subscription and
 * each receives only the events matching the keys it asked for.
 */
@Log4j2
public class CacheSubscriptionRequestPublisher<I extends Reusable, K extends Reusable, V extends Reusable> extends ObservingCacheRequestPublisher<I,K,V, String, String, String> implements CacheSubscriptions, NearCacheReprimer {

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
     * Optional local near cache. When present, whole-cache hydrating subscriptions are served from this
     * local copy instead of asking the cluster for a per-subscriber snapshot. {@code null} disables the
     * near cache (the default, used by the HTTP near cache which manages its own).
     */
    private final NearCacheManager<Object> nearCacheManager;

    /**
     * The session id used for the single internal subscription that keeps the near cache warm for a
     * cache, independent of any client sessions.
     */
    private final String nearCacheSessionId;

    /** Caches currently kept warm in the near cache (subscribed by the near cache session). */
    private final Set<String> nearWarmCaches = ConcurrentHashMap.newKeySet();

    /**
     * The registry and domain tag the near cache hit counter is recorded against, captured in
     * {@link #registerMetrics}. {@code null} when metrics are not wired (the counter is then a no-op).
     */
    private MeterRegistry meterRegistry;
    private String metricsDomain;

    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher) {
        this(rbPublisher, null, null);
    }

    /**
     * @param rbPublisher        the request publisher.
     * @param nearCacheManager   the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param nearCacheSessionId the session id for the internal near cache subscription (required when
     *                           {@code nearCacheManager} is non-null).
     */
    public CacheSubscriptionRequestPublisher(CacheRequestPublisher rbPublisher, NearCacheManager<Object> nearCacheManager,
                                             String nearCacheSessionId) {
        super(rbPublisher);
        this.nearCacheManager = nearCacheManager;
        this.nearCacheSessionId = nearCacheSessionId;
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

    /**
     * Register this publisher's subscription gauges on a Micrometer registry so the web gateway's
     * {@code /prometheus} endpoint exposes the live subscriber and subscription counts. The gauges are
     * sampled from the subscription state at scrape time, so they are always consistent with it. The
     * internal near-cache warming session is excluded, so the counts reflect client subscriptions only.
     *
     * @param registry the meter registry to register on.
     * @param domain   the cache domain this publisher serves ({@code cache} or {@code counters}),
     *                 attached as the {@code domain} tag.
     */
    public void registerMetrics(MeterRegistry registry, String domain) {
        this.meterRegistry = registry;
        this.metricsDomain = domain;
        Gauge.builder(WebGatewayMetrics.SUBSCRIPTIONS_ACTIVE, this, p -> p.countSubscriptions(false))
                .tag("domain", domain).tag("type", "whole")
                .description("Active whole-cache subscriptions (one client session on one cache).")
                .register(registry);
        Gauge.builder(WebGatewayMetrics.SUBSCRIPTIONS_ACTIVE, this, p -> p.countSubscriptions(true))
                .tag("domain", domain).tag("type", "keyed")
                .description("Active keyed subscriptions (one client session on specific keys of a cache).")
                .register(registry);
        Gauge.builder(WebGatewayMetrics.SUBSCRIBERS_ACTIVE, this, CacheSubscriptionRequestPublisher::countSubscriberSessions)
                .tag("domain", domain)
                .description("Distinct client sessions holding at least one subscription.")
                .register(registry);

        // Dedicated near-cache gauges, meaningful only when this publisher is backed by a near cache.
        if (isNearCacheEnabled()) {
            Gauge.builder(WebGatewayMetrics.NEAR_WARM_CACHES, this, p -> p.nearWarmCaches.size())
                    .tag("domain", domain)
                    .description("Caches currently kept warm in the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_SUBSCRIBERS, this, p -> p.countNearSubscribers(false))
                    .tag("domain", domain).tag("type", "whole")
                    .description("Distinct client sessions subscribed to whole caches served by the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_SUBSCRIBERS, this, p -> p.countNearSubscribers(true))
                    .tag("domain", domain).tag("type", "keyed")
                    .description("Distinct client sessions subscribed to specific keys served by the near cache.")
                    .register(registry);
            Gauge.builder(WebGatewayMetrics.NEAR_PATCH_SUBSCRIBERS, this, CacheSubscriptionRequestPublisher::countPatchSubscribers)
                    .tag("domain", domain)
                    .description("Distinct client sessions holding a PATCH-mode subscription served by the near cache.")
                    .register(registry);
        }
    }

    /**
     * Count the distinct client sessions holding at least one subscription of the requested kind,
     * excluding the internal near-cache warming session. A session subscribed to both whole caches and
     * specific keys is counted under each kind.
     *
     * @param keyed {@code true} to count sessions with keyed subscriptions, {@code false} for whole-cache ones.
     * @return the number of matching distinct subscriber sessions.
     */
    private double countNearSubscribers(boolean keyed) {
        Set<String> sessions = new HashSet<>();
        for (var consumers : cacheSubscriptions.values()) {
            for (var consumer : consumers) {
                if (Objects.equals(consumer.sessionId, nearCacheSessionId)) {
                    continue;
                }
                boolean consumerKeyed = consumer.keys != null && !consumer.keys.isEmpty();
                if (consumerKeyed == keyed) {
                    sessions.add(consumer.sessionId);
                }
            }
        }
        return sessions.size();
    }

    /**
     * Count active subscriptions of the requested kind, excluding the internal near-cache session.
     *
     * @param keyed {@code true} to count keyed subscriptions, {@code false} for whole-cache ones.
     * @return the number of matching subscriptions.
     */
    private double countSubscriptions(boolean keyed) {
        long count = 0;
        for (var consumers : cacheSubscriptions.values()) {
            for (var consumer : consumers) {
                if (Objects.equals(consumer.sessionId, nearCacheSessionId)) {
                    continue;
                }
                boolean consumerKeyed = consumer.keys != null && !consumer.keys.isEmpty();
                if (consumerKeyed == keyed) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Count the distinct client sessions holding at least one PATCH-mode (patch-generating) subscription,
     * excluding the internal near-cache session. These are the sessions whose updates are turned into
     * synthetic merge-patch deltas from the warm copy.
     *
     * @return the number of distinct patch-subscriber sessions.
     */
    private double countPatchSubscribers() {
        Set<String> sessions = new HashSet<>();
        for (var consumers : cacheSubscriptions.values()) {
            for (var consumer : consumers) {
                if (consumer.generatesPatch() && !Objects.equals(consumer.sessionId, nearCacheSessionId)) {
                    sessions.add(consumer.sessionId);
                }
            }
        }
        return sessions.size();
    }

    /**
     * Count the distinct client sessions holding at least one subscription, excluding the internal
     * near-cache session.
     *
     * @return the number of distinct subscriber sessions.
     */
    private double countSubscriberSessions() {
        Set<String> sessions = new HashSet<>();
        for (var consumers : cacheSubscriptions.values()) {
            for (var consumer : consumers) {
                if (!Objects.equals(consumer.sessionId, nearCacheSessionId)) {
                    sessions.add(consumer.sessionId);
                }
            }
        }
        return sessions.size();
    }

    /**
     * Record a near cache hit: one hydrating subscription on one cache served from the warm local copy
     * (replayed, no cluster snapshot). A no-op when metrics are not wired.
     *
     * @param keyed {@code true} for a keyed subscription, {@code false} for a whole-cache one.
     */
    private void recordNearHydrationServed(boolean keyed) {
        if (meterRegistry != null) {
            meterRegistry.counter(WebGatewayMetrics.NEAR_HYDRATIONS_SERVED,
                    "domain", metricsDomain, "type", keyed ? "keyed" : "whole").increment();
        }
    }

    /**
     * Record a non-hydrating subscription served from the near cache: one FULL subscription on one cache that
     * rode the near cache session's existing shared cluster subscription instead of opening a redundant
     * per-subscriber one. No snapshot is replayed; this counts the cluster subscribe that was avoided. A no-op
     * when metrics are not wired.
     *
     * @param keyed {@code true} for a keyed subscription, {@code false} for a whole-cache one.
     */
    private void recordNearSubscriptionServed(boolean keyed) {
        if (meterRegistry != null) {
            meterRegistry.counter(WebGatewayMetrics.NEAR_SUBSCRIPTIONS_SERVED,
                    "domain", metricsDomain, "type", keyed ? "keyed" : "whole").increment();
        }
    }

    /**
     * Record one synthetic patch generation for a near-cache PATCH subscriber: a merge-patch {@code delta},
     * a full {@code baseline} (first-seen key, nothing to diff against), or a {@code suppressed} no-op delta.
     * A no-op when metrics are not wired.
     *
     * @param outcome the patch outcome tag value ({@code delta} / {@code baseline} / {@code suppressed}).
     */
    private void recordNearPatch(String outcome) {
        if (meterRegistry != null) {
            meterRegistry.counter(WebGatewayMetrics.NEAR_PATCHES,
                    "domain", metricsDomain, "outcome", outcome).increment();
        }
    }

    private static String clusterSubscriptionKey(String cacheId, String key, SubscriptionMode mode) {
        return cacheId + '\u0001' + (key == null ? "" : key) + '\u0001' + mode.name();
    }

    /**
     * A subscriber consumer that only receives events for the specific keys it subscribed to. A {@code null}
     * or empty key set denotes a whole-cache subscription that receives updates for every key.
     */
    private static final class KeyFilteredConsumer implements IdentifiableConsumer<String, CacheUpdateEvent> {
        private final String sessionId;
        private final Set<String> keys;
        private final Consumer<CacheUpdateEvent> delegate;
        /**
         * Whether this subscriber wants near-cache-generated patch deltas: full-value updates it rides from
         * the warm local copy are turned into {@code PATCH_ITEM} merge-patch deltas (see
         * {@link #handleCacheEntryUpdated}). The initial hydration is always sent as full {@code ADD_ITEM}
         * values regardless, so the subscriber has a baseline to apply deltas onto.
         */
        private final boolean generatePatch;

        KeyFilteredConsumer(String sessionId, Set<String> keys, boolean generatePatch, Consumer<CacheUpdateEvent> delegate) {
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
        public void accept(CacheUpdateEvent cacheUpdateEvent) {
            delegate.accept(cacheUpdateEvent);
        }

        boolean matches(String key) {
            return keys == null || keys.isEmpty() || (key != null && keys.contains(key));
        }

        boolean generatesPatch() {
            return generatePatch;
        }
    }

    /**
     * Subscribe a session to whole-cache updates for the given caches.
     *
     * @param cluster     The cluster to use.
     * @param subscriptionFailureHandler   The handler for subscription failures.
     * @param cacheIds     The caches to subscribe to.
     * @param sessionId   The client session ID.
     * @param requestId   The request ID.
     * @param sendSnapshot Whether to request initial state hydration.
     * @param consumer    The consumer of {@link CacheUpdateEvent}.
     */
    @Override
    public void subscribeToCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, List<String> cacheIds,
                                 String sessionId, String requestId, boolean sendSnapshot, Consumer<CacheUpdateEvent> consumer) {
        subscribeToCache(cluster, subscriptionFailureHandler, () -> {}, cacheIds, null, SubscriptionMode.FULL, sessionId, requestId, sendSnapshot, consumer);
    }

    /**
     * Subscribe to cache updates for specific keys and a specific subscription mode.
     *
     * @param cluster                    The cluster to use.
     * @param subscriptionFailureHandler The handler for subscription failures.
     * @param cacheIds                   The caches to subscribe to (parallel to {@code keys}).
     * @param keys                       The subscription keys parallel to {@code cacheIds}; a {@code null} entry (or
     *                                   {@code null} list) means a whole-cache subscription for that cache.
     * @param mode                       The subscription mode ({@link SubscriptionMode#FULL} or {@link SubscriptionMode#PATCH}).
     * @param sessionId                  The client session ID.
     * @param requestId                  The request ID.
     * @param sendSnapshot               Whether to request initial state hydration.
     * @param consumer                   The consumer of {@link CacheUpdateEvent}.
     */
    @Override
    public void subscribeToCache(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                                 List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                                 String requestId, boolean sendSnapshot, Consumer<CacheUpdateEvent> consumer) {
        var effectiveMode = mode == null ? SubscriptionMode.FULL : mode;

        // Near-cache-backed serving applies to client subscriptions, whole-cache or key-based, in FULL or
        // PATCH mode, whether or not they hydrate; the internal near cache session itself always takes the
        // plain path. Serving a
        // subscription from the near cache requires the cache to already be warm (the one exception, below,
        // is a cold whole-cache FULL subscription, which warms it): a key snapshot carries only the requested
        // keys and a PATCH subscription has no full baseline to diff against, so neither can warm a full local
        // copy. PATCH mode on a warm cache is served by generating merge-patch deltas locally from the warm
        // copy (see handleCacheEntryUpdated); PATCH on a cold cache takes the plain cluster path.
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
                doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, effectiveMode,
                        sessionId, requestId, false, false, generatePatch, consumer);
                // Count the cluster subscribe avoided, per cache, mirroring the hydration-served hit signal.
                new LinkedHashSet<>(cacheIds).forEach(c -> recordNearSubscriptionServed(!wholeCache));
                return;
            }
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, effectiveMode,
                    sessionId, requestId, true, sendSnapshot, false, consumer);
            return;
        }

        // A cache whose local copy already holds data can hydrate this subscriber entirely from the near
        // cache, avoiding a per-subscriber cluster snapshot. Only one cluster subscription per cache ever
        // requests a snapshot: the first (cold) subscriber. Requesting a snapshot a second time returns
        // DUPLICATE_SUBSCRIPTION on the shared cluster session, which (for counter caches) carries no
        // entries - so we must never rely on a second snapshot subscribe.
        var distinctCaches = new LinkedHashSet<>(cacheIds);
        boolean allHaveLocalData = distinctCaches.stream().allMatch(nearCacheManager::contains);

        if (allHaveLocalData) {
            // Ride the near cache session's existing whole-cache cluster subscription without touching the
            // cluster, and hydrate this subscriber from the local copy - the whole cache, or just the keys it
            // asked for, always as full ADD_ITEM baseline values. Live updates (filtered to those keys) keep
            // flowing through the shared subscription; for a PATCH-mode subscriber they are turned into
            // merge-patch deltas computed from the warm copy.
            boolean generatePatch = (effectiveMode == SubscriptionMode.PATCH);
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, effectiveMode,
                    sessionId, requestId, false, false, generatePatch, consumer);
            var keysByCache = groupKeysByCache(cacheIds, keys);
            for (var cacheId : distinctCaches) {
                replayNearCache(cacheId, keysByCache.get(cacheId), requestId, consumer);
                // Near cache hit: this cache was hydrated from the warm local copy, not the cluster.
                recordNearHydrationServed(!wholeCache);
            }
        } else if (wholeCache && effectiveMode == SubscriptionMode.FULL) {
            // At least one cache is cold. Hydrate this subscriber from the cluster snapshot (the single
            // SUCCESS subscribe) while teeing its events into the near cache to warm it, then register the
            // internal near cache session (without its own snapshot) so the local copy stays warm and
            // pinned after this client disconnects.
            Consumer<CacheUpdateEvent> teeConsumer = event -> {
                nearCacheManager.handleCacheUpdate(event);
                consumer.accept(event);
            };
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, effectiveMode,
                    sessionId, requestId, true, true, false, teeConsumer);
            for (var cacheId : distinctCaches) {
                if (nearWarmCaches.add(cacheId)) {
                    registerNearCacheSession(cluster, cacheId);
                }
            }
        } else {
            // Cold and either key-based or PATCH mode: a key snapshot cannot warm a full local copy, and a
            // PATCH subscription has no warm baseline to diff against, so take the plain cluster path and leave
            // the near cache as it is. A whole-cache FULL subscription or an explicit prime will warm it, after
            // which later subscriptions (including PATCH) are served locally.
            doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, effectiveMode,
                    sessionId, requestId, true, sendSnapshot, false, consumer);
        }
    }

    /**
     * Register the internal near cache session as a (non-snapshot) subscriber to a cache, so the shared
     * cluster subscription and the local copy survive client churn until near caching is explicitly
     * stopped. The local copy's initial contents are warmed by the triggering client's teed snapshot; the
     * near cache session only needs to keep receiving live updates, so it never requests its own snapshot
     * (which would be a DUPLICATE_SUBSCRIPTION carrying no entries for counter caches).
     *
     * @param cluster The cluster to use.
     * @param cacheId The cache to keep warm.
     */
    private void registerNearCacheSession(AeronCache cluster, String cacheId) {
        log.info("Registering near cache session for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> {}, () -> {}, List.of(cacheId), null, SubscriptionMode.FULL,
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
        log.info("Priming near cache for cacheId {}", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> nearWarmCaches.remove(cacheId), () -> {}, List.of(cacheId), null,
                SubscriptionMode.FULL, nearCacheSessionId, requestId, true, true, false, nearConsumer);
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
        clusterSubscriptions.clear();
        cacheSubscriptions.clear();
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
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        var requestId = UUID.randomUUID().toString();
        Consumer<CacheUpdateEvent> nearConsumer = nearCacheManager::handleCacheUpdate;
        doSubscribe(cluster, v -> nearWarmCaches.remove(cacheId), () -> {}, List.of(cacheId), null,
                SubscriptionMode.FULL, nearCacheSessionId, requestId, true, true, false, nearConsumer, onComplete);
        return true;
    }

    /**
     * Replay the current contents of a near-cached cache to a subscriber as {@code ADD_ITEM} events,
     * hydrating it from the local copy. A key-filtered subscriber receives only the keys it asked for; a
     * whole-cache subscriber (empty or {@code null} key set) receives every key.
     *
     * @param cacheId   The cache to replay.
     * @param keys      The keys to replay, or {@code null}/empty to replay the whole cache.
     * @param requestId The request ID to stamp the replayed events with.
     * @param consumer  The subscriber to hydrate.
     */
    private void replayNearCache(String cacheId, Set<String> keys, String requestId, Consumer<CacheUpdateEvent> consumer) {
        NearCache<String, Object> nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        boolean allKeys = (keys == null || keys.isEmpty());
        nearCache.snapshot().forEach((key, value) -> {
            if (allKeys || keys.contains(key)) {
                consumer.accept(new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, value, requestId));
            }
        });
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
     * Stop near caching a cache: drop the internal near cache subscription (so the local copy stops
     * being updated and, if no client sessions remain, the cluster subscription is released) and remove
     * the local copy. Active client subscriptions are not affected.
     *
     * @param cluster the cluster to use.
     * @param cacheId the cache to stop near caching.
     * @return true if a local near cache copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        nearWarmCaches.remove(cacheId);
        var requestId = UUID.randomUUID().toString();
        unsubscribeSession(cluster, requestId, nearCacheSessionId, cacheId);
        return nearCacheManager != null && nearCacheManager.remove(cacheId);
    }

    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<CacheUpdateEvent> consumer) {
        doSubscribe(cluster, subscriptionFailureHandler, subscriptionAckHandler, cacheIds, keys, mode, sessionId,
                requestId, clusterSubscribe, sendSnapshot, generatePatch, consumer, () -> {});
    }

    /**
     * As {@link #doSubscribe}, additionally invoking {@code onSnapshotComplete} exactly once when the cluster
     * subscription's hydration snapshot has fully landed (its end-of-batch marker) or terminated without one.
     * Used by {@link #reprimeNearCache} to learn when a re-primed cache is warm again.
     */
    private void doSubscribe(AeronCache cluster, Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                             List<String> cacheIds, List<String> keys, SubscriptionMode mode, String sessionId,
                             String requestId, boolean clusterSubscribe, boolean sendSnapshot, boolean generatePatch,
                             Consumer<CacheUpdateEvent> consumer, Runnable onSnapshotComplete) {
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
            sendCacheSubscriptionRequest(cluster, requestId, subscribeCacheIds, subscribeKeys, subscribeModes, sendSnapshot, subscriptionFailureHandler, subscriptionAckHandler, consumer, onSnapshotComplete);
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
            subscriptionAckHandler.run();
            onSnapshotComplete.run();
        }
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

    /**
     * Send a request to the cluster to subscribe to cache updates.
     *
     * @param cluster   The cluster to use.
     * @param requestId The request ID.
     * @param cacheId   The IDs of the caches we want to subscribe to on the cluster side.
     * @param keys      The keys parallel to {@code cacheId}; a {@code null} entry means a whole-cache subscription.
     * @param modes     The subscription modes parallel to {@code cacheId}.
     */
    private void sendCacheSubscriptionRequest(AeronCache cluster, String requestId, List<String> cacheId, List<String> keys,
                                              List<SubscriptionMode> modes, boolean sendSnapshot,
                                              Consumer<Void> subscriptionFailureHandler, Runnable subscriptionAckHandler,
                                              Consumer<CacheUpdateEvent> streamingEventConsumer, Runnable onSnapshotComplete) {
        // The whole subscribe is one atomic cluster command, so the first confirmed result means every
        // requested subscription in the batch is live. Ack exactly once for the request.
        var acked = new java.util.concurrent.atomic.AtomicBoolean(false);
        // The snapshot may arrive in several batches; fire onSnapshotComplete exactly once, on the terminal
        // result - the end-of-batch marker for a successful snapshot, or any non-success (which carries no
        // further batches).
        var completed = new java.util.concurrent.atomic.AtomicBoolean(false);
        sendCacheSubscribe(requestId, cacheId, keys, modes, sendSnapshot, subscriptionResult -> {
            if (subscriptionResult.getStatus() != CacheOperationStatus.SUCCESS) {
                var errorMsg = "Couldn't subscribe to cache " + cacheId + ", status=" + subscriptionResult.getStatus();
                log.warn(errorMsg);

                if (subscriptionResult.getStatus() != CacheOperationStatus.DUPLICATE_SUBSCRIPTION) {
                    log.warn("Calling subscription failure handler to close session");
                    subscriptionFailureHandler.accept(null);
                }
                else{
                    log.warn("Not calling subscription failure handler");
                }
            }

            var status = subscriptionResult.getStatus();
            if ((status == CacheOperationStatus.SUCCESS || status == CacheOperationStatus.DUPLICATE_SUBSCRIPTION)
                    && acked.compareAndSet(false, true)) {
                subscriptionAckHandler.run();
            }

            if(subscriptionResult.getEntries()!=null && !subscriptionResult.getEntries().isEmpty()){
                subscriptionResult.getEntries().forEach((k, v) -> {
                    CacheUpdateEvent.EventType eventType = CacheUpdateEvent.EventType.ADD_ITEM;
                    var ik = String.valueOf(k.value());
                    var iv = (v.value());
                    streamingEventConsumer.accept(new CacheUpdateEvent(subscriptionResult.getCacheId().toString(), eventType, ik, iv, requestId));
                });
            }

            boolean terminal = (status == CacheOperationStatus.SUCCESS) ? subscriptionResult.isEob() : true;
            if (terminal && completed.compareAndSet(false, true)) {
                onSnapshotComplete.run();
            }
        });
    }

    /**
     * Send a request to the cluster to unsubscribe from cache updates.
     *
     * @param cluster   The cluster to use.
     * @param requestId The request ID.
     * @param cacheId   The ID of the cache we want to unsubscribe from on the cluster side.
     */
    private void sendCacheUnsubscribeRequest(AeronCache cluster, String requestId, String cacheId) {
        sendCacheUnsubscribe(requestId, cacheId, unsubscribeResult -> {
            if (unsubscribeResult.getStatus() != CacheOperationStatus.SUCCESS) {
                log.warn("Couldn't unsubscribe from cache {}, request ID {}", cacheId, requestId);
            } else {
                var removedSubscriptions = cacheSubscriptions.remove(cacheId);
                if (removedSubscriptions != null) {
                    log.info("Removed {} subscriptions to cacheId {}", removedSubscriptions.size(), cacheId);
                }
                clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
            }
        });
    }

    /**
     * Remove a client session's subscriptions across all caches. If removing a session leaves a cache
     * with no subscribers, a cluster side unsubscribe is sent for that cache.
     *
     * @param cluster     The cluster to use.
     * @param requestId   The request ID.
     * @param sessionId   The client session we want to remove.
     */
    protected void removeSession(AeronCache cluster, String requestId, String sessionId) {
        cacheSubscriptions.forEach((cacheId, consumers) -> {
            var removed = consumers.removeIf(p -> p.getId().equals(sessionId));
            if (removed) {
                log.info("Removed session ID: {} subscription to cacheId: {}", sessionId, cacheId);
                if (consumers.isEmpty()) {
                    log.info("Removed last client subscription on cacheId: {}", cacheId);
                    sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
                    cacheSubscriptions.remove(cacheId);
                    clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
                }
            }
        });
    }

    /**
     * Remove a single client session's subscription to a single cache in response to an explicit
     * unsubscribe request (used by the bidirectional protocol). If this was the last subscriber to the
     * cache, a cluster side unsubscribe is sent.
     *
     * @param cluster     The cluster to use.
     * @param requestId   The request ID.
     * @param sessionId   The client session we want to unsubscribe.
     * @param cacheId     The cache to unsubscribe from.
     */
    public void unsubscribeSession(AeronCache cluster, String requestId, String sessionId, String cacheId) {
        var consumers = cacheSubscriptions.get(cacheId);
        if (consumers == null) {
            return;
        }
        var removed = consumers.removeIf(p -> p.getId().equals(sessionId));
        if (removed && consumers.isEmpty()) {
            log.info("Removed last client subscription on cacheId: {} via explicit unsubscribe", cacheId);
            sendCacheUnsubscribeRequest(cluster, requestId, cacheId);
            cacheSubscriptions.remove(cacheId);
            clusterSubscriptions.removeIf(k -> k.startsWith(cacheId + '\u0001'));
        }
    }

    @Override
    public void handleCacheCleared(ClearCacheResult<I> clearCacheResult) {
        // Fire the request/response command callback (drives any pending command response) before
        // dispatching streaming events to subscribers.
        super.handleCacheCleared(clearCacheResult);
        var subscribers = cacheSubscriptions.get(clearCacheResult.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(clearCacheResult.getCacheId());
            var eventType = CacheUpdateEvent.EventType.CLEAR_CACHE;
            subscribers.forEach(c -> {
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, null, null, clearCacheResult.getRequestId()));
                } catch (Exception e) {

                }
            });
        }
    }

    @Override
    public void handleCacheDeleted(DeleteCacheResult<I> deleteCacheResult) {
        super.handleCacheDeleted(deleteCacheResult);
        // A deleted cache is no longer warm; the near cache copy is dropped by handleCacheUpdate.
        nearWarmCaches.remove(String.valueOf(deleteCacheResult.getCacheId().value()));
        var subscribers = cacheSubscriptions.get(deleteCacheResult.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(deleteCacheResult.getCacheId());
            var eventType = CacheUpdateEvent.EventType.DELETE_CACHE;
            subscribers.forEach(c -> {
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, null, null, deleteCacheResult.getRequestId()));
                } catch (Exception e) {

                }
            });
        }
    }

    @Override
    public void handleCacheEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult) {
        super.handleCacheEntryRemoved(removeCacheEntryResult);
        var subscribers = cacheSubscriptions.get(removeCacheEntryResult.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(removeCacheEntryResult.getCacheId());
            var eventType = CacheUpdateEvent.EventType.REMOVE_ITEM;
            var key = removeCacheEntryResult.getKey().value().toString();
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, key, null, removeCacheEntryResult.getRequestId()));
                } catch (Exception e) {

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
            // computed old -> new. Only a full (non-cluster-patch) JSON string update can be turned into a delta.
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
                        c.accept(new CacheUpdateEvent(cacheId, eventType, key, value, requestId));
                    }
                } catch (Exception e) {

                }
            });
        }
    }

    /**
     * Emit a near-cache-generated update to a patch subscriber: a merge-patch {@code PATCH_ITEM} delta when
     * the warm copy already held a value for the key, or a full {@code ADD_ITEM} value otherwise - either
     * because a first-seen key had nothing to diff against (baseline), or because a valid patch could not be
     * built from the two values (fallback). Only a delta that comes out empty (no effective change) is dropped,
     * so the subscriber is not woken for a no-op write; a patch-generation failure must still deliver the whole
     * value, or the subscriber would silently retain stale state.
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
            c.accept(new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId));
            recordNearPatch("baseline");
            return;
        }
        var result = MERGE_PATCH_COMPUTER.computeMergePatch(prevJson, newJson);
        if (result.isDelta()) {
            c.accept(new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.PATCH_ITEM, key, result.delta(), requestId));
            recordNearPatch("delta");
        } else if (result.isFailed()) {
            // Could not build a valid patch - send the whole value so the subscriber does not go stale.
            c.accept(new CacheUpdateEvent(cacheId, CacheUpdateEvent.EventType.ADD_ITEM, key, newJson, requestId));
            recordNearPatch("full_fallback");
        } else {
            recordNearPatch("suppressed");
        }
    }

    @Override
    public void handleCounterIncremented(IncrementCounterResult<I, K> result) {
        super.handleCounterIncremented(result);
        var subscribers = cacheSubscriptions.get(result.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(result.getCacheId());
            var eventType = CacheUpdateEvent.EventType.ADD_ITEM;
            var key = result.getKey().value().toString();
            var value = result.getCounterValue();
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, key, value, result.getRequestId()));
                } catch (Exception e) {

                }
            });
        }
    }

    @Override
    public void handleCounterDecremented(DecrementCounterResult<I, K> result) {
        super.handleCounterDecremented(result);
        var subscribers = cacheSubscriptions.get(result.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(result.getCacheId());
            var eventType = CacheUpdateEvent.EventType.ADD_ITEM;
            var key = result.getKey().value().toString();
            var value = result.getCounterValue();
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, key, value, result.getRequestId()));
                } catch (Exception e) {

                }
            });
        }
    }

    @Override
    public void handleCounterSet(SetCounterResult<I, K> result) {
        super.handleCounterSet(result);
        var subscribers = cacheSubscriptions.get(result.getCacheId().value());

        if (subscribers != null) {
            var cacheId = String.valueOf(result.getCacheId());
            var eventType = CacheUpdateEvent.EventType.ADD_ITEM;
            var key = result.getKey().value().toString();
            var value = result.getCounterValue();
            subscribers.forEach(c -> {
                if (!c.matches(key)) {
                    return;
                }
                try {
                    c.accept(new CacheUpdateEvent(cacheId, eventType, key, value, result.getRequestId()));
                } catch (Exception e) {

                }
            });
        }
    }
}
