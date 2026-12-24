package com.bhf.aeroncache.gateway.services.near;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;

import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.gateway.metrics.GatewayMetrics;
import com.bhf.aeroncache.gateway.metrics.NoOpGatewayMetrics;
import com.bhf.aeroncache.gateway.model.CachesByPrimeState;
import com.bhf.aeroncache.gateway.model.DeferredHydration;
import com.bhf.aeroncache.gateway.model.GatewayStreamUpdate;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.types.ReusableBytes;
import com.bhf.aeroncache.services.near.NearCacheReprimer;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Owns the near cache lifecycle for a {@link GatewaySubscriptionPublisher}: which caches are kept warm, their prime
 * state, priming, re-priming and stopping, and replaying the warm local copy to hydrating subscribers.
 *
 * <p>The cluster subscriptions that keep a local copy warm are still registered through the owning publisher (via
 * {@link NearCacheSubscriptions}) so they share its {@code (cacheId, key, mode)} de-duplication and fan-out; this
 * type only decides when the internal near cache session subscribes, unsubscribes or is reset.
 *
 * <p>Threading: hydration on subscribe runs on the gateway ingress thread; prime settlement and deferred hydration
 * on the cluster egress thread; priming and stopping on HTTP threads. Each replaying thread has its own
 * {@link GatewayStreamUpdate} carrier.
 */
@Log4j2
public final class GatewayNearCacheCoordinator implements NearCacheReprimer {

    private final NearCacheManager<Object> nearCacheManager;
    private final String sessionId;
    private final NearCacheSubscriptions subscriptions;
    private final Set<String> warmCaches;
    private final Map<String, NearCachePriming> primingCaches;
    private final GatewayStreamUpdate ingressReplayUpdate = new GatewayStreamUpdate();
    private final GatewayStreamUpdate egressReplayUpdate = new GatewayStreamUpdate();
    // Per-carrier owning cacheId/key buffers: the snapshot's String cacheId and keys are encoded into these so a replay
    // can drive the byte-keyed stream-update carrier without allocating per entry. One set per thread that replays
    // (ingress and egress), matching the two carriers above, since each carrier is single-thread owned.
    private final ReusableBytes ingressReplayCacheId = new ReusableBytes();
    private final ReusableBytes egressReplayCacheId = new ReusableBytes();
    private final ReusableBytes ingressReplayKey = new ReusableBytes();
    private final ReusableBytes egressReplayKey = new ReusableBytes();
    private final NearCachePatchEmitter patchEmitter;

    private GatewayMetrics metrics = new NoOpGatewayMetrics();
    private String metricsDomain = "cache";

    /**
     * @param nearCacheManager the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param sessionId        the internal near cache session id (required when {@code nearCacheManager} is non-null).
     */
    public GatewayNearCacheCoordinator(NearCacheManager<Object> nearCacheManager, String sessionId,
                                       NearCacheSubscriptions subscriptions) {
        this(nearCacheManager, sessionId, subscriptions, true);
    }

    /**
     * @param nearCacheManager the local near cache to warm and hydrate from, or {@code null} to disable.
     * @param sessionId        the internal near cache session id (required when {@code nearCacheManager} is non-null).
     * @param concurrent       {@code true} for thread-safe bookkeeping (when more than one thread touches the
     *                         near cache); {@code false} when a single agent thread owns every access, which
     *                         drops the concurrency overhead.
     */
    public GatewayNearCacheCoordinator(NearCacheManager<Object> nearCacheManager, String sessionId,
                                       NearCacheSubscriptions subscriptions, boolean concurrent) {
        this.nearCacheManager = nearCacheManager;
        this.sessionId = sessionId;
        this.subscriptions = subscriptions;
        this.warmCaches = concurrent ? ConcurrentHashMap.newKeySet() : new HashSet<>();
        this.primingCaches = concurrent ? new ConcurrentHashMap<>() : new HashMap<>();
        this.patchEmitter = new NearCachePatchEmitter(nearCacheManager,
                outcome -> metrics.onNearPatch(metricsDomain, outcome));
    }

    public void setMetrics(GatewayMetrics metrics, String domain) {
        this.metrics = metrics;
        this.metricsDomain = domain;
    }

    @Override
    public boolean isNearCacheEnabled() {
        return nearCacheManager != null;
    }

    @Override
    public Set<String> warmNearCaches() {
        return Set.copyOf(warmCaches);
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
     * Prime a cache's near cache before any hydrating subscriber arrives, so the first one is served from the local
     * copy. The near cache session requests the snapshot itself. An already-warm cache is left alone, which also
     * avoids a second snapshot subscribe that the cluster would reject as an entry-less duplicate.
     *
     * @return true if priming was started, false if the cache was already warm or the near cache is disabled.
     */
    public boolean primeNearCache(AeronCache cluster, String cacheId) {
        if (!isNearCacheEnabled() || !warmCaches.add(cacheId)) {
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
        if (!warmCaches.add(cacheId)) {
            onComplete.run();
            return true;
        }
        log.info("Re-priming near cache for cacheId {} after reconnect", cacheId);
        startPrime(cacheId, onComplete);
        return true;
    }

    /**
     * Stop near caching a cache: unsubscribe the near cache session (releasing the cluster subscription if no client
     * remains) and drop the local copy. Client subscriptions are unaffected.
     *
     * @return true if a local copy existed and was removed.
     */
    public boolean stopNearCaching(AeronCache cluster, String cacheId) {
        warmCaches.remove(cacheId);
        primingCaches.remove(cacheId);
        subscriptions.unsubscribe(sessionId, cacheId);
        return isNearCacheEnabled() && nearCacheManager.remove(cacheId);
    }

    @Override
    public void clearNearCacheState() {
        if (isNearCacheEnabled()) {
            for (var cacheId : nearCacheManager.cacheIds()) {
                nearCacheManager.remove(cacheId);
            }
        }
        warmCaches.clear();
        primingCaches.clear();
        subscriptions.clear();
    }

    public boolean isInternalSession(String candidateSessionId) {
        return Objects.equals(candidateSessionId, sessionId);
    }

    public int warmCacheCount() {
        return warmCaches.size();
    }

    /** Whether the near cache holds a local copy of every one of the caches (never true for no caches). */
    public boolean allWarm(List<String> cacheIds) {
        return isNearCacheEnabled() && !cacheIds.isEmpty()
                && new LinkedHashSet<>(cacheIds).stream().allMatch(nearCacheManager::contains);
    }

    /** Whether a cache's prime has landed, so its local copy is complete enough to hydrate a subscriber from. */
    public boolean isPrimed(String cacheId) {
        var priming = primingCaches.get(cacheId);
        return priming != null && priming.isReady();
    }

    /**
     * Split caches by prime state. Claiming a cold cache is an atomic {@code putIfAbsent}, so of several concurrent
     * subscribers exactly one becomes its primer and the rest wait for that prime.
     */
    public CachesByPrimeState classifyByPrimeState(Set<String> cacheIds) {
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

    /** Hydrate a subscriber from a cache's local copy, limited to {@code keys} if any. Called on the ingress thread. */
    public void hydrateOnIngress(String cacheId, Set<String> keys, String requestId, boolean keyed,
                                 Consumer<GatewayStreamUpdate> updates) {
        replay(cacheId, keys, requestId, ingressReplayUpdate, ingressReplayCacheId, ingressReplayKey, updates);
        metrics.onNearCacheHydrationServed(metricsDomain, keyed);
    }

    /**
     * Queue a subscriber to be hydrated when a priming cache's prime lands. A prime that lands first can't drop the
     * subscriber: it is hydrated straight away instead, on the ingress thread.
     */
    public void deferOrHydrate(NearCachePriming priming, DeferredHydration deferred, Consumer<GatewayStreamUpdate> ingressUpdates) {
        if (!priming.deferUnlessReady(deferred)) {
            hydrateOnIngress(deferred.cacheId(), null, deferred.requestId(), false, ingressUpdates);
        }
    }

    /** Write each update into the near cache before passing it on, to warm the local copy from a primer's snapshot. */
    public Consumer<GatewayStreamUpdate> tee(Consumer<GatewayStreamUpdate> updates) {
        return update -> {
            writeToNearCache(update);
            updates.accept(update);
        };
    }

    /**
     * Register the near cache session on newly warmed caches with no snapshot of its own (the primer's teed snapshot
     * warms the copy), so the cluster subscription and local copy outlive the client that primed them.
     */
    public void pinPrimedCaches(List<String> cacheIds) {
        var warmedAny = false;
        for (var cacheId : cacheIds) {
            if (warmCaches.add(cacheId)) {
                log.info("Registering near cache session for cacheId {}", cacheId);
                subscriptions.subscribe(sessionId, cacheId, false, this::writeToNearCache, succeeded -> { });
                warmedAny = true;
            }
        }
        if (warmedAny) {
            subscriptions.warmCachesChanged();
        }
    }

    /** Settle a prime once its snapshot ends: mark the cache primed if the snapshot landed, otherwise roll it back. */
    public void settlePrime(String cacheId, boolean succeeded) {
        if (succeeded) {
            markPrimedAndHydrateDeferred(cacheId);
        } else {
            rollbackPrime(cacheId);
        }
    }

    /** A deleted cache is no longer warm. Its local copy is dropped by the near cache session's delete event. */
    public void onCacheDeleted(String cacheId) {
        primingCaches.remove(cacheId);
        if (warmCaches.remove(cacheId)) {
            subscriptions.warmCachesChanged();
        }
    }

    public NearCachePatchEmitter patchEmitter() {
        return patchEmitter;
    }

    private void startPrime(String cacheId, Runnable onComplete) {
        primingCaches.putIfAbsent(cacheId, new NearCachePriming());
        subscriptions.subscribe(sessionId, cacheId, true, this::writeToNearCache, succeeded -> {
            settlePrime(cacheId, succeeded);
            onComplete.run();
        });
    }

    private void writeToNearCache(GatewayStreamUpdate update) {
        final Object value = update.value();
        final Reusable<?> cacheId = update.cacheId();
        // A full add carrying a buffer-backed cacheId, key and value (the zero-copy egress case) is stored straight
        // from their bytes, with no String at all - the near cache copies them into its own owning storage. Every other
        // update (patch merges, which need the value as JSON text; removes/clears; counter longs) goes through the
        // decomposed-field path, materialising the cacheId/key and copying a reused buffer-backed value to a stable
        // String first.
        if (update.eventType() == CacheUpdateEvent.EventType.ADD_ITEM
                && value instanceof ReusableBytes valueBytes && update.key() instanceof ReusableBytes keyBytes
                && cacheId instanceof ReusableBytes cacheIdBytes) {
            nearCacheManager.putValueView(cacheIdBytes.value(), keyBytes.value(), valueBytes.value());
        } else {
            nearCacheManager.handleCacheUpdate(text(cacheId), update.eventType(), text(update.key()), nearValue(value));
        }
    }

    private static Object nearValue(Object value) {
        return value instanceof ReusableBytes bytes ? bytes.asText() : value;
    }

    /** The String form of a stream update's cacheId/key for the String-facing near cache methods; {@code null} stays null. */
    private static String text(Reusable<?> field) {
        if (field == null) {
            return null;
        }
        return field instanceof TextValue text ? text.asText() : String.valueOf(field.value());
    }

    /** Mark a cache primed and hydrate the subscribers waiting on it. Runs on the egress thread. */
    private void markPrimedAndHydrateDeferred(String cacheId) {
        var priming = primingCaches.get(cacheId);
        if (priming == null) {
            return;
        }
        for (var deferred : priming.markReady()) {
            try {
                replay(deferred.cacheId(), null, deferred.requestId(), egressReplayUpdate, egressReplayCacheId,
                        egressReplayKey, deferred.egress().updates());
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
        if (warmCaches.remove(cacheId)) {
            subscriptions.warmCachesChanged();
        }
        if (priming != null) {
            priming.drainPending().forEach(deferred -> deferred.egress().failure().accept(null));
        }
    }

    /**
     * Replay a cache's local copy to a subscriber as {@code ADD_ITEM} events, limited to {@code keys} if any.
     * {@code carrier} must be the update flyweight owned by the calling thread.
     */
    private void replay(String cacheId, Set<String> keys, String requestId, GatewayStreamUpdate carrier,
                        ReusableBytes cacheIdHolder, ReusableBytes keyHolder, Consumer<GatewayStreamUpdate> updates) {
        var nearCache = nearCacheManager.get(cacheId);
        if (nearCache == null) {
            return;
        }
        var allKeys = (keys == null || keys.isEmpty());
        // The cacheId is constant across the replay, so encode it into the carrier's owning buffer once up front.
        cacheIdHolder.copyFromUtf8(cacheId);
        nearCache.snapshot().forEach((key, value) -> {
            if (allKeys || keys.contains(key)) {
                // Encode the snapshot's String key into the carrier's owning key buffer so the update is driven
                // byte-backed, like a live one; the subscriber encodes it before the next entry overwrites the buffer.
                keyHolder.copyFromUtf8(key);
                carrier.set(cacheIdHolder, CacheUpdateEvent.EventType.ADD_ITEM, keyHolder, value, requestId);
                updates.accept(carrier);
            }
        });
    }
}
