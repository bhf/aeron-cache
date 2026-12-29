package com.bhf.aeroncache.services.cache.subscription;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheEntryUpdateResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.IncrementCounterResult;
import com.bhf.aeroncache.models.results.RemoveCacheEntryResult;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.CacheResponseBytesMapObservers;
import com.bhf.aeroncache.types.ReusableBytes;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Streaming and near caching by a publisher whose results are decoded to bytes. The results are reused between
 * messages, as the client's listener does.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class CacheSubscriptionRequestPublisherBytesTest {

    private static final String CACHE = "caché";

    private final AeronCache cluster = mock(AeronCache.class);
    private final List<CacheUpdateEvent<?>> events = new ArrayList<>();
    private final Consumer<StreamingUpdate> consumer = update -> events.add(update.toEvent());
    private final CacheEntryUpdateResult<ReusableBytes, ReusableBytes, ReusableBytes> updated =
            new CacheEntryUpdateResult<>(new ReusableBytes(), new ReusableBytes(), new ReusableBytes());
    private final CacheSubscriptionResult<ReusableBytes, ReusableBytes, ReusableBytes> subscribed =
            new CacheSubscriptionResult<>(new ReusableBytes());

    private NearCacheManager<Object> near;
    private CacheSubscriptionRequestPublisher sut;

    @BeforeEach
    void setUp() {
        near = ServiceLoader.load(NearCacheManagerFactory.class).findFirst().orElseThrow().createBytesKeyedNearCacheManager(false);
        sut = new CacheSubscriptionRequestPublisher(mock(CacheRequestPublisher.class), near, "near", false,
                new CacheResponseBytesMapObservers<>(false)) {
        };
    }

    @Test
    @DisplayName("A whole-cache subscriber gets each kind of update as text")
    void shouldStreamUpdates() {
        subscribe("s1", null, SubscriptionMode.FULL, false, "sub");

        update("k1", "v1", false);
        update("k2", "{}", true);
        increment("n", 7);
        remove("k1", CacheOperationStatus.SUCCESS);
        clear();

        assertEquals(List.of(
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.ADD_ITEM, "k1", "v1", "r"),
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.PATCH_ITEM, "k2", "{}", "r"),
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.ADD_ITEM, "n", 7L, "r"),
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.REMOVE_ITEM, "k1", null, "r"),
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.CLEAR_CACHE, null, null, "r")), events);
    }

    @Test
    @DisplayName("A keyed subscriber gets only its keys")
    void shouldFilterByKey() {
        subscribe("s1", "clé", SubscriptionMode.FULL, false, "sub");

        update("other", "v", false);
        update("clé", "v", false);

        assertEquals(List.of("clé"), events.stream().map(CacheUpdateEvent::itemKey).toList());
    }

    @Test
    @DisplayName("Updates stop once the last subscriber leaves, and resume when one returns")
    void shouldForgetCacheWithLastSubscriber() {
        subscribe("s1", null, SubscriptionMode.FULL, false, "sub");
        sut.unsubscribeSession(cluster, "unsub", "s1", CACHE);
        update("k", "v1", false);
        assertTrue(events.isEmpty());

        subscribe("s1", null, SubscriptionMode.FULL, false, "sub");
        update("k", "v2", false);
        assertEquals(1, events.size());
    }

    @Test
    @DisplayName("A cold subscriber's snapshot and later updates warm the near cache, which hydrates the next one")
    void shouldWarmAndReplayNearCache() {
        subscribe("s1", null, SubscriptionMode.FULL, true, "sub");
        snapshot("sub", false, "k1", "v1");
        snapshot("sub", true, "k2", "v2");
        assertEquals(List.of("v1", "v2"), events.stream().map(CacheUpdateEvent::itemValue).toList());
        update("k1", "newer", false);
        remove("k2", CacheOperationStatus.SUCCESS);
        events.clear();

        subscribe("s2", null, SubscriptionMode.FULL, true, "sub2");
        subscribe("s3", "k1", SubscriptionMode.FULL, true, "sub3");

        assertEquals(List.of(new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.ADD_ITEM, "k1", "newer", "sub2"),
                new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.ADD_ITEM, "k1", "newer", "sub3")), events);
    }

    @Test
    @DisplayName("A cluster patch is merged into the near cache")
    void shouldMergePatchIntoNearCache() {
        subscribe("s1", null, SubscriptionMode.FULL, true, "sub");
        snapshot("sub", true, "k", "{\"a\":1,\"b\":2}");

        update("k", "{\"b\":3}", true);

        assertEquals("{\"a\":1,\"b\":3}", near.get(CACHE).get("k").toString());
    }

    @Test
    @DisplayName("A patch subscriber on a warm cache gets the difference from the value held before")
    void shouldGeneratePatchFromNearCache() {
        subscribe("s1", null, SubscriptionMode.FULL, true, "sub");
        snapshot("sub", true, "k", "{\"a\":1,\"b\":2}");
        subscribe("patch", null, SubscriptionMode.PATCH, false, "sub2");
        sut.unsubscribeSession(cluster, "unsub", "s1", CACHE);
        events.clear();

        update("k", "{\"a\":1,\"b\":3}", false);

        assertEquals(List.of(new CacheUpdateEvent<>(CACHE, CacheUpdateEvent.EventType.PATCH_ITEM, "k", "{\"b\":3}", "r")), events);
    }

    @Test
    @DisplayName("A failed remove only drops the key from the near cache")
    void shouldOnlyTellNearCacheOfFailedRemove() {
        subscribe("s1", null, SubscriptionMode.FULL, true, "sub");
        snapshot("sub", true, "k", "v");
        events.clear();

        remove("k", CacheOperationStatus.UNKNOWN_KEY);

        assertTrue(events.isEmpty());
        assertNull(near.get(CACHE).get("k"));
    }

    private void subscribe(String session, String key, SubscriptionMode mode, boolean snapshot, String requestId) {
        sut.subscribeToCache(cluster, failure -> { }, () -> { }, List.of(CACHE), key == null ? null : List.of(key), mode,
                session, requestId, snapshot, consumer);
    }

    private void update(String key, String value, boolean patch) {
        updated.getCacheId().copyFrom(CACHE);
        updated.getKey().copyFrom(key);
        updated.getValue().copyFrom(value);
        updated.setPatch(patch);
        updated.requestId().wrapRequestId(bytes("r"));
        sut.handleCacheEntryUpdated(updated);
    }

    private void snapshot(String requestId, boolean endOfBatch, String key, String value) {
        subscribed.getCacheId().copyFrom(CACHE);
        subscribed.entries = new HashMap<>();
        subscribed.entries.put(ReusableBytes.build(key), ReusableBytes.build(value));
        subscribed.setStatus(CacheOperationStatus.SUCCESS);
        subscribed.setEob(endOfBatch);
        subscribed.requestId().wrapRequestId(bytes(requestId));
        sut.handleCacheSubscribeResponse(subscribed);
    }

    private void increment(String key, long value) {
        var result = new IncrementCounterResult<>(ReusableBytes.build(CACHE), ReusableBytes.build(key));
        result.setCounterValue(value);
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.requestId().wrapRequestId(bytes("r"));
        sut.handleCounterIncremented(result);
    }

    private void remove(String key, CacheOperationStatus status) {
        var result = new RemoveCacheEntryResult<>(ReusableBytes.build(CACHE), ReusableBytes.build(key));
        result.setStatus(status);
        result.requestId().wrapRequestId(bytes("r"));
        sut.handleCacheEntryRemoved(result);
    }

    private void clear() {
        var result = new ClearCacheResult<>(ReusableBytes.build(CACHE));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.requestId().wrapRequestId(bytes("r"));
        sut.handleCacheCleared(result);
    }

    private static UnsafeBuffer bytes(String text) {
        return new UnsafeBuffer(text.getBytes(UTF_8));
    }
}
