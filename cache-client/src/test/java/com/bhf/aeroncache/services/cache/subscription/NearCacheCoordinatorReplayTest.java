package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.CacheUpdateEvent.EventType;
import com.bhf.aeroncache.models.TextValue;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.services.cache.CacheClientCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Replays of a near cache to a subscriber, which run in chunks with live updates in between. */
@ExtendWith(MockitoExtension.class)
class NearCacheCoordinatorReplayTest {

    private static final String CACHE = "cacheA";
    private static final int ENTRIES = NearCacheCoordinator.REPLAY_CHUNK * 2 + 3;

    @Mock
    NearCacheCoordinator.InternalSubscriptions subscriptions;

    private final Deque<CacheClientCommand> queue = new ArrayDeque<>();
    private final List<CacheUpdateEvent<Object>> replayed = new ArrayList<>();
    /** What the subscriber holds after applying every event it was sent, in order. */
    private final Map<String, Object> subscriber = new HashMap<>();

    private NearCacheManager<Object> nearCacheManager;
    private NearCacheCoordinator coordinator;

    @Test
    void withoutATaskRunnerEverythingIsReplayedAtOnce() {
        givenEntries(false);
        coordinator.setTaskRunner(null);

        replay(null);

        assertEquals(ENTRIES, replayed.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTaskRunnerSplitsAReplayIntoChunks(boolean bytes) {
        givenEntries(bytes);

        replay(null);

        assertEquals(NearCacheCoordinator.REPLAY_CHUNK, replayed.size());
        assertEquals(2, drain());
        assertEquals(ENTRIES, replayed.size());
        assertSubscriberMatchesNearCache();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anUpdateBetweenChunksIsNotOverwrittenByAnOlderValue(boolean bytes) {
        givenEntries(bytes);
        replay(null);

        everyKey().forEach(key -> live(EventType.ADD_ITEM, key, "new " + key));
        drain();

        everyKey().forEach(key -> assertEquals("new " + key, subscriber.get(key)));
        assertSubscriberMatchesNearCache();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEntryRemovedBetweenChunksDoesNotReappear(boolean bytes) {
        givenEntries(bytes);
        replay(null);

        everyKey().forEach(key -> live(EventType.REMOVE_ITEM, key, null));
        live(EventType.ADD_ITEM, "k0", "back again");
        drain();

        assertEquals(Map.of("k0", "back again"), subscriber);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCacheClearedBetweenChunksStaysEmpty(boolean bytes) {
        givenEntries(bytes);
        replay(null);

        live(EventType.CLEAR_CACHE, null, null);
        drain();

        assertTrue(subscriber.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCacheDeletedBetweenChunksStaysEmpty(boolean bytes) {
        givenEntries(bytes);
        replay(null);

        live(EventType.DELETE_CACHE, null, null);
        drain();

        assertTrue(subscriber.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keyedSubscribersGetCurrentValuesToo(boolean bytes) {
        givenEntries(bytes);
        var keys = new LinkedHashSet<>(everyKey());
        keys.add("not held");
        replay(keys);

        live(EventType.REMOVE_ITEM, "k1", null);
        live(EventType.ADD_ITEM, "k" + (ENTRIES - 1), "new");
        live(EventType.REMOVE_ITEM, "k" + (ENTRIES - 2), null);
        drain();

        assertEquals("new", subscriber.get("k" + (ENTRIES - 1)));
        assertFalse(subscriber.containsKey("k" + (ENTRIES - 2)));
        assertSubscriberMatchesNearCache();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stoppingNearCachingFirstCompletesAnyReplay(boolean bytes) {
        givenEntries(bytes);
        replay(null);
        replay(null);

        assertTrue(coordinator.stopNearCaching(null, CACHE));

        assertEquals(2 * ENTRIES, replayed.size());
        drain();
        assertEquals(2 * ENTRIES, replayed.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void losingTheClusterDropsAnyReplay(boolean bytes) {
        givenEntries(bytes);
        replay(null);

        coordinator.clearNearCacheState();
        drain();

        assertEquals(NearCacheCoordinator.REPLAY_CHUNK, replayed.size());
    }

    private void givenEntries(boolean bytes) {
        var factory = ServiceLoader.load(NearCacheManagerFactory.class).findFirst().orElseThrow();
        nearCacheManager = bytes ? factory.createBytesKeyedNearCacheManager(false) : factory.createNearCacheManager(false);
        coordinator = new NearCacheCoordinator(nearCacheManager, "near-session", subscriptions, new SubscriptionMetrics(), false);
        coordinator.setTaskRunner(queue::add);
        everyKey().forEach(key -> nearCacheManager.put(CACHE, key, "old " + key));
    }

    private static List<String> everyKey() {
        var keys = new ArrayList<String>();
        for (int i = 0; i < ENTRIES; i++) {
            keys.add("k" + i);
        }
        return keys;
    }

    private void replay(Set<String> keys) {
        coordinator.replay(CACHE, keys, "req-1", update -> {
            replayed.add(update.toEvent());
            subscriber.put(update.itemKey(), String.valueOf(update.itemValue()));
        });
    }

    /** An update from the cluster, which reaches both the near cache and the subscriber. */
    private void live(EventType eventType, String key, Object value) {
        nearCacheManager.handleCacheUpdate(CACHE, eventType, key, value);
        switch (eventType) {
            case ADD_ITEM -> subscriber.put(key, value);
            case REMOVE_ITEM -> subscriber.remove(key);
            default -> subscriber.clear();
        }
    }

    /** Run queued chunks as the agent would. Returns how many there were. */
    private int drain() {
        int chunks = 0;
        while (!queue.isEmpty()) {
            queue.poll().execute();
            chunks++;
        }
        return chunks;
    }

    private void assertSubscriberMatchesNearCache() {
        var held = new HashMap<String, Object>();
        nearCacheManager.get(CACHE).snapshot().forEach((key, value) -> held.put(key,
                value instanceof TextValue text ? text.asText() : value));
        assertEquals(held, subscriber);
    }
}
