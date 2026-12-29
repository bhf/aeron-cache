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
 * Counter-cache behaviour: creating counter caches, add/read/increment/decrement/set of counter entries,
 * streaming counter updates, counter stats, removal, and clear-then-delete. Shared by every gateway
 * backend via {@link AbstractGatewayEndToEndTest}.
 */
interface GatewayCounterTests extends GatewayEndToEndTestSupport {

    @Test
    @DisplayName("Should create a counter cache, add a counter entry and read it back")
    default void shouldCreateCounterCacheAddAndReadEntry() {
        // Arrange
        var cacheId = uniqueCache("counter");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var getCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "hits", 5L, TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act
        client().getCounterEntry(getCorr, cacheId, "hits");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(getCorr));

        // Assert
        var response = listener().commandResponses.get(getCorr);
        assertEquals(OperationStatus.SUCCESS, response.status());
        assertEquals("5", response.value());
    }

    @Test
    @DisplayName("Should increment a counter, return the new value and stream it to subscribers")
    default void shouldIncrementCounterAndStreamUpdate() {
        // Arrange
        var cacheId = uniqueCache("counter-inc");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var incCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "hits", 0L, TTL_NONE);
        awaitCommandSuccess(addCorr);

        client().subscribe(subCorr, List.of(cacheId), false, true);
        awaitSubscribeAck(subCorr);

        // Act
        client().incrementCounter(incCorr, cacheId, "hits", 5L, TTL_NONE);
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(incCorr));

        // Assert: the command reports the accumulated value...
        var response = listener().commandResponses.get(incCorr);
        assertEquals(OperationStatus.SUCCESS, response.status());
        assertEquals("5", response.value());
        // ...and the new value is streamed to counter subscribers as an ADD_ITEM update.
        await().atMost(30, SECONDS).until(() -> listener().streamUpdates.stream()
                .anyMatch(u -> u.eventType() == UpdateEventType.ADD_ITEM
                        && u.cacheId().equals(cacheId)
                        && u.key().equals("hits")
                        && u.value().equals("5")));
    }

    @Test
    @DisplayName("Should stream each counter change exactly once to a subscriber on the requesting gateway")
    default void shouldStreamEachCounterChangeOnce() {
        // Arrange
        var cacheId = uniqueCache("counter-once");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var subCorr = correlationId();
        var incCorr = correlationId();
        var decCorr = correlationId();
        var setCorr = correlationId();
        var markerCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "hits", 0L, TTL_NONE);
        awaitCommandSuccess(addCorr);
        client().subscribe(subCorr, List.of(cacheId), false, true);
        awaitSubscribeAck(subCorr);

        // Act: the marker is streamed last, so once it arrives any duplicate has arrived too.
        client().incrementCounter(incCorr, cacheId, "hits", 5L, TTL_NONE);
        awaitCommandSuccess(incCorr);
        client().decrementCounter(decCorr, cacheId, "hits", 2L, TTL_NONE);
        awaitCommandSuccess(decCorr);
        client().setCounter(setCorr, cacheId, "hits", 42L, TTL_NONE);
        awaitCommandSuccess(setCorr);
        client().addCounterEntry(markerCorr, cacheId, "marker", 1L, TTL_NONE);
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.ADD_ITEM, cacheId, "marker"));

        // Assert
        assertEquals(List.of("5", "3", "42"), streamedValues(cacheId, "hits"));
    }

    @Test
    @DisplayName("Should report a failed counter change to the requester without streaming it to subscribers")
    default void shouldNotStreamFailedCounterChanges() {
        // Arrange
        var cacheId = uniqueCache("counter-failed");
        var createCorr = correlationId();
        var subCorr = correlationId();
        var incCorr = correlationId();
        var decCorr = correlationId();
        var setCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().subscribe(subCorr, List.of(cacheId), false, true);
        awaitSubscribeAck(subCorr);

        // Act: the marker is streamed last, so once it arrives any failed change has arrived too.
        client().incrementCounter(incCorr, cacheId, "missing", 5L, TTL_NONE);
        client().decrementCounter(decCorr, cacheId, "missing", 2L, TTL_NONE);
        client().setCounter(setCorr, cacheId, "missing", 42L, TTL_NONE);
        client().addCounterEntry(correlationId(), cacheId, "marker", 1L, TTL_NONE);
        await().atMost(30, SECONDS).until(() -> streamed(UpdateEventType.ADD_ITEM, cacheId, "marker"));

        // Assert
        for (var corr : List.of(incCorr, decCorr, setCorr)) {
            await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(corr));
            assertEquals(OperationStatus.UNKNOWN_KEY, listener().commandResponses.get(corr).status());
        }
        assertEquals(List.of(), streamedValues(cacheId, "missing"));
    }

    @Test
    @DisplayName("Should decrement a counter and return the new value")
    default void shouldDecrementCounter() {
        // Arrange
        var cacheId = uniqueCache("counter-dec");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var decCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "gauge", 10L, TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act
        client().decrementCounter(decCorr, cacheId, "gauge", 4L, TTL_NONE);
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(decCorr));

        // Assert
        var response = listener().commandResponses.get(decCorr);
        assertEquals(OperationStatus.SUCCESS, response.status());
        assertEquals("6", response.value());
    }

    @Test
    @DisplayName("Should set a counter to an absolute value and return it")
    default void shouldSetCounter() {
        // Arrange
        var cacheId = uniqueCache("counter-set");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var setCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "gauge", 1L, TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act
        client().setCounter(setCorr, cacheId, "gauge", 42L, TTL_NONE);
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(setCorr));

        // Assert
        var response = listener().commandResponses.get(setCorr);
        assertEquals(OperationStatus.SUCCESS, response.status());
        assertEquals("42", response.value());
    }

    @Test
    @DisplayName("Should stream all counter entries and report counter cache stats")
    default void shouldStreamCounterEntriesAndStats() {
        // Arrange
        var cacheId = uniqueCache("counter-entries");
        var createCorr = correlationId();
        var addCorr1 = correlationId();
        var addCorr2 = correlationId();
        var entriesCorr = correlationId();
        var statsCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr1, cacheId, "a", 1L, TTL_NONE);
        awaitCommandSuccess(addCorr1);
        client().addCounterEntry(addCorr2, cacheId, "b", 2L, TTL_NONE);
        awaitCommandSuccess(addCorr2);

        // Act: stream the counter entries...
        client().getCounterEntries(entriesCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(entriesCorr));

        // ...and read the counter cache stats.
        client().getCounterStats(statsCorr);
        await().atMost(30, SECONDS).until(() -> listener().statsComplete.containsKey(statsCorr));

        // Assert
        assertEquals(OperationStatus.SUCCESS, listener().entriesStatus.get(entriesCorr));
        assertEquals(Map.of("a", "1", "b", "2"), listener().entriesAccumulated.get(entriesCorr));
        assertTrue(statFor(statsCorr, cacheId).isPresent(),
                "expected counter stats to include the created counter cache " + cacheId);
    }

    @Test
    @DisplayName("Should remove a single counter entry, leaving the others intact")
    default void shouldRemoveCounterEntry() {
        // Arrange
        var cacheId = uniqueCache("counter-remove");
        var createCorr = correlationId();
        var addCorr1 = correlationId();
        var addCorr2 = correlationId();
        var removeCorr = correlationId();
        var getCorr = correlationId();
        var entriesCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr1, cacheId, "hits", 7L, TTL_NONE);
        awaitCommandSuccess(addCorr1);
        client().addCounterEntry(addCorr2, cacheId, "misses", 9L, TTL_NONE);
        awaitCommandSuccess(addCorr2);

        // Act
        client().removeCounterEntry(removeCorr, cacheId, "hits");
        awaitCommandSuccess(removeCorr);

        // Assert: the removed counter reads back as UNKNOWN_KEY...
        client().getCounterEntry(getCorr, cacheId, "hits");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(getCorr));
        assertEquals(OperationStatus.UNKNOWN_KEY, listener().commandResponses.get(getCorr).status());

        // ...while the sibling counter survives.
        client().getCounterEntries(entriesCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(entriesCorr));
        assertEquals(Map.of("misses", "9"), listener().entriesAccumulated.get(entriesCorr));
    }

    @Test
    @DisplayName("Should clear and then delete a counter cache")
    default void shouldClearAndDeleteCounterCache() {
        // Arrange
        var cacheId = uniqueCache("counter-clear-delete");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var clearCorr = correlationId();
        var entriesCorr = correlationId();
        var deleteCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        client().addCounterEntry(addCorr, cacheId, "hits", 3L, TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act: clear empties the counter cache...
        client().clearCounterCache(clearCorr, cacheId);
        awaitCommandSuccess(clearCorr);

        client().getCounterEntries(entriesCorr, cacheId);
        await().atMost(30, SECONDS).until(() -> listener().entriesComplete.containsKey(entriesCorr));

        // ...and delete removes the cache itself.
        client().deleteCounterCache(deleteCorr, cacheId);
        awaitCommandSuccess(deleteCorr);

        // Assert: the clear emptied the cache...
        assertEquals(Map.of(), listener().entriesAccumulated.getOrDefault(entriesCorr, Map.of()));

        // ...and the deleted counter cache is absent from counter stats.
        var statsCorr = correlationId();
        client().getCounterStats(statsCorr);
        await().atMost(30, SECONDS).until(() -> listener().statsComplete.containsKey(statsCorr));
        assertTrue(statFor(statsCorr, cacheId).isEmpty(),
                "expected deleted counter cache " + cacheId + " to be absent from counter stats");
    }
}
