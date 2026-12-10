package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regular-cache CRUD behaviour: creating caches, adding/reading/removing entries, clearing and deleting
 * caches, cache stats, and accumulating an entries response across batch boundaries. Shared by every
 * gateway backend via {@link AbstractGatewayEndToEndTest}.
 */
interface GatewayCrudTests extends GatewayEndToEndTestSupport {

    @Test
    @DisplayName("Should create a cache, add entries and stream them back with end-of-batch")
    default void shouldCreateCacheAddEntriesAndStreamThemBack() {
        // Arrange
        var cacheId = uniqueCache("entries");
        var createCorr = correlationId();
        var addCorr1 = correlationId();
        var addCorr2 = correlationId();
        var getCorr = correlationId();

        // Act
        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        client().addEntry(addCorr1, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr1);
        client().addEntry(addCorr2, cacheId, "k2", "v2", TTL_NONE);
        awaitCommandSuccess(addCorr2);

        client().getEntries(getCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(getCorr));

        // Assert
        assertEquals(OperationStatus.SUCCESS, listener().entriesStatus.get(getCorr));
        assertEquals(Map.of("k1", "v1", "k2", "v2"), listener().entriesAccumulated.get(getCorr));
    }

    @Test
    @DisplayName("Should return cache stats streamed back with end-of-batch")
    default void shouldReturnCacheStats() {
        // Arrange
        var cacheId = uniqueCache("stats");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var statsCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr, cacheId, "sk", "sv", TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act
        client().getStats(statsCorr);
        await().atMost(30, SECONDS).until(() -> listener().statsComplete.containsKey(statsCorr));

        // Assert
        var stats = listener().statsAccumulated.get(statsCorr);
        assertTrue(stats.stream().anyMatch(s -> s.cacheId().equals(cacheId)),
                "expected stats to include the created cache " + cacheId);
    }

    @Test
    @DisplayName("Should read a single entry back by key, and report UNKNOWN_KEY for a missing key")
    default void shouldGetSingleEntryByKey() {
        // Arrange
        var cacheId = uniqueCache("get-entry");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var getCorr = correlationId();
        var missingCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act: read the entry that exists...
        client().getEntry(getCorr, cacheId, "k1");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(getCorr));

        // ...and one that does not.
        client().getEntry(missingCorr, cacheId, "missing");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(missingCorr));

        // Assert
        var found = listener().commandResponses.get(getCorr);
        assertEquals(OperationStatus.SUCCESS, found.status());
        assertEquals("k1", found.key());
        assertEquals("v1", found.value());

        assertEquals(OperationStatus.UNKNOWN_KEY, listener().commandResponses.get(missingCorr).status());
    }

    @Test
    @DisplayName("Should remove a single entry, stream a REMOVE_ITEM update and leave the others intact")
    default void shouldRemoveEntryAndStreamRemoveItem() {
        // Arrange
        var cacheId = uniqueCache("remove");
        var createCorr = correlationId();
        var addCorr1 = correlationId();
        var addCorr2 = correlationId();
        var subCorr = correlationId();
        var removeCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr1, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr1);
        client().addEntry(addCorr2, cacheId, "k2", "v2", TTL_NONE);
        awaitCommandSuccess(addCorr2);

        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Act
        client().removeEntry(removeCorr, cacheId, "k1");
        awaitCommandSuccess(removeCorr);

        // Assert: subscribers see a REMOVE_ITEM update...
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.REMOVE_ITEM, cacheId, "k1"));
        // ...and only the removed entry is gone; the sibling survives.
        assertEquals(Map.of("k2", "v2"), fetchEntries(cacheId));
    }

    @Test
    @DisplayName("Should clear a cache, stream a CLEAR_CACHE update and empty the cache")
    default void shouldClearCacheAndStreamClearCacheEvent() {
        // Arrange
        var cacheId = uniqueCache("clear");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var clearCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr);

        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Act
        client().clearCache(clearCorr, cacheId);
        awaitCommandSuccess(clearCorr);

        // Assert: subscribers see a CLEAR_CACHE update, and the cache is emptied...
        await().atMost(30, SECONDS).until(() -> streamedCacheEvent(UpdateEventType.CLEAR_CACHE, cacheId));
        assertEquals(Map.of(), fetchEntries(cacheId));

        // ...but the cache itself still exists, now with zero entries.
        var statsCorr = correlationId();
        client().getStats(statsCorr);
        await().atMost(30, SECONDS).until(() -> listener().statsComplete.containsKey(statsCorr));
        var stat = statFor(statsCorr, cacheId);
        assertTrue(stat.isPresent(), "expected stats to include the cleared cache " + cacheId);
        assertEquals(0L, stat.get().size(), "cleared cache should have zero entries");
    }

    @Test
    @DisplayName("Should delete a cache, stream a DELETE_CACHE update and drop it from cache stats")
    default void shouldDeleteCacheAndStreamDeleteCacheEvent() {
        // Arrange
        var cacheId = uniqueCache("delete");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var deleteCorr = correlationId();
        var statsCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addEntry(addCorr, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr);

        client().subscribe(subCorr, List.of(cacheId), false, false);
        awaitSubscribeAck(subCorr);

        // Act
        client().deleteCache(deleteCorr, cacheId);
        awaitCommandSuccess(deleteCorr);

        // Assert: subscribers see a DELETE_CACHE update...
        await().atMost(30, SECONDS).until(() -> streamedCacheEvent(UpdateEventType.DELETE_CACHE, cacheId));
        // ...and the deleted cache is absent from stats.
        client().getStats(statsCorr);
        await().atMost(30, SECONDS).until(() -> listener().statsComplete.containsKey(statsCorr));
        assertTrue(statFor(statsCorr, cacheId).isEmpty(),
                "expected deleted cache " + cacheId + " to be absent from stats");
    }

    @Test
    @DisplayName("Should return all entries accumulated across multiple batches when more than one batch is needed")
    default void shouldReturnAllEntriesAcrossMultipleBatches() {
        // Arrange - add more entries than fit in a single 100-entry batch so the result spans multiple frames.
        var cacheId = uniqueCache("entries-batched");
        var createCorr = correlationId();
        var getCorr = correlationId();
        int entryCount = 250;

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        for (int i = 0; i < entryCount; i++) {
            var addCorr = correlationId();
            client().addEntry(addCorr, cacheId, "k" + i, "v" + i, TTL_NONE);
            awaitCommandSuccess(addCorr);
        }

        // Act
        client().getEntries(getCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(getCorr));

        // Assert - every entry is present, so nothing was dropped across batch boundaries.
        var entries = listener().entriesAccumulated.get(getCorr);
        assertEquals(entryCount, entries.size(),
                "expected all " + entryCount + " entries to be accumulated across batches");
        for (int i = 0; i < entryCount; i++) {
            assertEquals("v" + i, entries.get("k" + i), "missing or wrong value for k" + i);
        }
    }
}
