package com.bhf.aeroncache.services.subscription;

import com.bhf.aeroncache.models.CompoundCacheKey;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.requests.CacheUnsubscribeRequestDetails;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.subscription.metrics.SubscriptionServiceMetrics;
import io.aeron.cluster.service.ClientSession;
import lombok.extern.log4j.Log4j2;
import org.agrona.MutableDirectBuffer;
import org.agrona.collections.ObjectHashSet;
import org.agrona.concurrent.IdleStrategy;

import java.util.*;
import java.util.function.Supplier;

@Log4j2
public class CacheSubscriptionServiceImpl<I extends Reusable, K extends Reusable, V extends Reusable> implements CacheSubscriptionService<I,K,V> {

    private final IdleStrategy idleStrategy;
    private final CacheSubscriptionResult<I,K,V> subscriptionResult;
    private final CacheUnsubscribeResult<I> unsubscribeResult;
    private final Supplier<I> indexSupplier;
    private final Supplier<K> keySupplier;
    private final SubscriptionServiceMetrics metrics;
    // These sets reuse their iterator, so sending an update to subscribers does not allocate one.
    private final Map<I, ObjectHashSet<ClientSession>> wholeCacheSubscriptions = new HashMap<>();
    private final Map<CompoundCacheKey<I, K>, ObjectHashSet<ClientSession>> keySubscriptions = new HashMap<>();
    private final CompoundCacheKey<I, K> keyLookupKey;
    private final ObjectHashSet<ClientSession> sessionUnionScratch = new ObjectHashSet<>();
    private final ObjectHashSet<ClientSession> noSessions = new ObjectHashSet<>();

    /**
     * Current number of active subscriptions, where one subscription is one session registered against
     * one subscription target (a whole cache or a key). Maintained incrementally and mirrored to
     * {@link SubscriptionServiceMetrics#setActiveSubscriptions(long)} whenever it changes.
     */
    private int activeSubscriptions;

    public CacheSubscriptionServiceImpl(IdleStrategy idleStrategy,
                                        CacheSubscriptionResult<I, K, V> subscriptionResult,
                                        CacheUnsubscribeResult<I> unsubscribeResult,
                                        Supplier<I> indexSupplier,
                                        Supplier<K> keySupplier,
                                        SubscriptionServiceMetrics metrics) {
        this.idleStrategy = idleStrategy;
        this.subscriptionResult = subscriptionResult;
        this.unsubscribeResult = unsubscribeResult;
        this.indexSupplier = indexSupplier;
        this.keySupplier = keySupplier;
        this.metrics = metrics;
        this.keyLookupKey = new CompoundCacheKey<>(indexSupplier.get(), keySupplier.get());
    }

    @Override
    public CacheSubscriptionResult<I,K,V> subscribe(ClientSession session, I cacheId, RequestId requestId) {
        ObjectHashSet<ClientSession> existingSubscribers = wholeCacheSubscriptions.get(cacheId);
        if (existingSubscribers == null) {
            existingSubscribers = new ObjectHashSet<>();
            var storedId = indexSupplier.get();
            storedId.copyFrom(cacheId);
            wholeCacheSubscriptions.put(storedId, existingSubscribers);
        }
        return recordSubscription(session, cacheId, existingSubscribers, requestId, true);
    }

    @Override
    public CacheSubscriptionResult<I,K,V> subscribe(ClientSession session, I cacheId, K key, RequestId requestId) {
        keyLookupKey.clear();
        keyLookupKey.getCacheId().copyFrom(cacheId);
        keyLookupKey.getKey().copyFrom(key);

        ObjectHashSet<ClientSession> existingSubscribers = keySubscriptions.get(keyLookupKey);
        if (existingSubscribers == null) {
            existingSubscribers = new ObjectHashSet<>();
            var storedKey = new CompoundCacheKey<>(indexSupplier.get(), keySupplier.get());
            storedKey.getCacheId().copyFrom(cacheId);
            storedKey.getKey().copyFrom(key);
            keySubscriptions.put(storedKey, existingSubscribers);
        }
        return recordSubscription(session, cacheId, existingSubscribers, requestId, false);
    }

    private CacheSubscriptionResult<I,K,V> recordSubscription(ClientSession session, I cacheId,
                                                              Set<ClientSession> subscribers, RequestId requestId,
                                                              boolean wholeCacheSubscription) {
        subscriptionResult.clear();
        subscriptionResult.requestId().copyFrom(requestId);
        subscriptionResult.getCacheId().copyFrom(cacheId);
        if (subscribers.add(session)) {
            subscriptionResult.setStatus(CacheOperationStatus.SUCCESS);
            activeSubscriptions++;
            metrics.setActiveSubscriptions(activeSubscriptions);
            if (wholeCacheSubscription) {
                metrics.onWholeCacheSubscription();
            } else {
                metrics.onKeySubscription();
            }
        } else {
            subscriptionResult.setStatus(CacheOperationStatus.DUPLICATE_SUBSCRIPTION);
            metrics.onDuplicateSubscription();
        }
        log.debug("Total subscriptions for cache {}: {}", cacheId, subscribers.size());
        return subscriptionResult;
    }

    @Override
    public CacheUnsubscribeResult<I> unsubscribe(CacheUnsubscribeRequestDetails<I> requestDetails,
                                                 ClientSession session) {
        unsubscribeResult.clear();
        unsubscribeResult.setRequestId(requestDetails.getRequestId());
        var cacheId = requestDetails.getCacheId();
        unsubscribeResult.getCacheId().copyFrom(cacheId);

        var subscribers = wholeCacheSubscriptions.get(cacheId);
        int removed = removeKeySubscriptions(session, cacheId);
        if (subscribers != null && subscribers.remove(session)) {
            removed++;
        }

        if (removed > 0) {
            log.info("Unsubscribed on cache {}, session {}, subscriptions removed: {}", cacheId, session.id(), removed);
            unsubscribeResult.setStatus(CacheOperationStatus.SUCCESS);
            activeSubscriptions -= removed;
            metrics.setActiveSubscriptions(activeSubscriptions);
            for (int i = 0; i < removed; i++) {
                metrics.onUnsubscription();
            }
        } else if (subscribers != null) {
            unsubscribeResult.setStatus(CacheOperationStatus.UNKNOWN_SUBSCRIPTION);
        } else {
            unsubscribeResult.setStatus(CacheOperationStatus.UNKNOWN_CACHE);
        }

        return unsubscribeResult;
    }

    /**
     * Remove a session's key subscriptions, dropping any key left with no subscribers.
     *
     * @param session The session to remove.
     * @param cacheId The cache to remove them from, or {@code null} for every cache.
     * @return the number of subscriptions removed.
     */
    private int removeKeySubscriptions(ClientSession session, I cacheId) {
        int removed = 0;
        var entries = keySubscriptions.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (cacheId != null && !entry.getKey().getCacheId().equals(cacheId)) {
                continue;
            }
            var subscribers = entry.getValue();
            if (subscribers.remove(session)) {
                removed++;
                log.debug("Removed key subscription for {}, sessionId: {}", entry.getKey(), session.id());
                if (subscribers.isEmpty()) {
                    entries.remove();
                }
            }
        }
        return removed;
    }

    void sendMessage(final ClientSession session, MutableDirectBuffer msgBuffer, int len) {
        idleStrategy.reset();
        while (session.offer(msgBuffer, 0, len) < 0) {
            idleStrategy.idle();
        }
        metrics.onUpdatePublished();
    }

    /**
     * Sessions that should receive an update for a specific key within a cache.
     * @param cacheId
     * @param key
     * @return
     */
    private Set<ClientSession> getSessionsForKey(I cacheId, K key) {
        var wholeCacheSessions = wholeCacheSubscriptions.getOrDefault(cacheId, noSessions);

        keyLookupKey.clear();
        keyLookupKey.getCacheId().copyFrom(cacheId);
        keyLookupKey.getKey().copyFrom(key);
        var keySessions = keySubscriptions.getOrDefault(keyLookupKey, noSessions);

        if (keySessions.isEmpty()) {
            return wholeCacheSessions;
        }
        if (wholeCacheSessions.isEmpty()) {
            return keySessions;
        }
        sessionUnionScratch.clear();
        sessionUnionScratch.addAll(wholeCacheSessions);
        sessionUnionScratch.addAll(keySessions);
        return sessionUnionScratch;
    }

    /**
     * All sessions subscribed to a cache, regardless of key.
     * @param cacheId
     * @return
     */
    private Set<ClientSession> getAllSessionsForCache(I cacheId) {
        var wholeCacheSessions = wholeCacheSubscriptions.getOrDefault(cacheId, noSessions);

        boolean keyMatched = false;
        for (var entry : keySubscriptions.entrySet()) {
            if (entry.getKey().getCacheId().equals(cacheId)) {
                if (!keyMatched) {
                    keyMatched = true;
                    sessionUnionScratch.clear();
                }
                sessionUnionScratch.addAll(entry.getValue());
            }
        }

        if (!keyMatched) {
            return wholeCacheSessions;
        }
        sessionUnionScratch.addAll(wholeCacheSessions);
        return sessionUnionScratch;
    }

    @Override
    public void handleDeleteCache(DeleteCacheResult<I> requestDetails, MutableDirectBuffer egressBuffer,
                                  int length,
                                  long excludeSessionId) {
        log.info("CHECKING SESSIONS FOR SENDING DELETE ON CACHE {}", requestDetails.getCacheId());
        for (var session : getAllSessionsForCache(requestDetails.getCacheId())) {
            log.info("CHECKING SESSION {}", session.id());
            if (session.id() != excludeSessionId) {
                log.info("Sending delete cache update to session: {}", session.id());
                sendMessage(session, egressBuffer, length);
            }
        }
    }

    @Override
    public void handleClearCache(ClearCacheResult<I> clearCacheResult, MutableDirectBuffer egressBuffer,
                                 int length,
                                 long excludeSessionId) {
        for (var session : getAllSessionsForCache(clearCacheResult.getCacheId())) {
            if (session.id() != excludeSessionId) {
                log.debug("Sending clear cache update to session: {}", session.id());
                sendMessage(session, egressBuffer, length);
            }
        }
    }

    @Override
    public void handleEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult,
                                   MutableDirectBuffer egressBuffer, int length, long excludeSessionId) {
        log.info("Sending entry removed to subscribers on cacheId {}", removeCacheEntryResult.getCacheId());
        for (var session : getSessionsForKey(removeCacheEntryResult.getCacheId(), removeCacheEntryResult.getKey())) {
            if (session.id() != excludeSessionId) {
                log.debug("Sending entry removed update to session: {}", session.id());
                sendMessage(session, egressBuffer, length);
            }
        }
    }

    @Override
    public void handleTimerEntryRemoved(RemoveCacheEntryResult<I, K> removeCacheEntryResult,
                                        MutableDirectBuffer egressBuffer, int length) {
        log.info("Sending entry removed on timer to subscribers on cacheId {}", removeCacheEntryResult.getCacheId());
        for (var session : getSessionsForKey(removeCacheEntryResult.getCacheId(), removeCacheEntryResult.getKey())) {
            log.debug("Sending entry removed on timer update to session: {}", session.id());
            sendMessage(session, egressBuffer, length);
        }
    }

    @Override
    public <VT extends Reusable> void handleEntryAdded(AddCacheEntryResult<I, K> addCacheEntryResult,
                                 MutableDirectBuffer egressBuffer, K key,
                                 VT value, int length) {
        log.info("Sending entry added to subscribers on cacheId {}", addCacheEntryResult.getCacheId());
        for (var session : getSessionsForKey(addCacheEntryResult.getCacheId(), key)) {
            log.debug("Sending entry added update to session: {}", session.id());
            sendMessage(session, egressBuffer, length);
        }
    }

    @Override
    public void handleCounterUpdated(I cacheId, K key, MutableDirectBuffer egressBuffer, int length,
                                     long excludeSessionId) {
        log.info("Sending counter updated to subscribers on cacheId {}", cacheId);
        for (var session : getSessionsForKey(cacheId, key)) {
            if (session.id() != excludeSessionId) {
                log.debug("Sending counter updated to session: {}", session.id());
                sendMessage(session, egressBuffer, length);
            }
        }
    }

    @Override
    public boolean hasSubscriber(I cacheId, K key) {
        return !getSessionsForKey(cacheId, key).isEmpty();
    }

    @Override
    public void onSessionClose(ClientSession session) {
        log.info("Handling client session closed, sessionId: {}", session.id());
        int removed = removeKeySubscriptions(session, null);
        for (var entry : wholeCacheSubscriptions.entrySet()) {
            if (entry.getValue().remove(session)) {
                removed++;
                log.info("Removed whole-cache subscription for cache {}, sessionId: {}", entry.getKey(), session.id());
            }
        }
        if (removed > 0) {
            activeSubscriptions -= removed;
            metrics.setActiveSubscriptions(activeSubscriptions);
        }
        metrics.onSessionClosed();
    }
}
