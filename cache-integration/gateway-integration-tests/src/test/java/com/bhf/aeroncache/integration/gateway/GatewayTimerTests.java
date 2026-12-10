package com.bhf.aeroncache.integration.gateway;

import com.bhf.aeroncache.gateway.client.model.GatewayTimer;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TTL/timer behaviour: scheduling and cancelling entry and counter removals, listing all pending timers
 * with their type/target/deadline, and accumulating a timers response across batch boundaries. Shared by
 * every gateway backend via {@link AbstractGatewayEndToEndTest}.
 */
interface GatewayTimerTests extends GatewayEndToEndTestSupport {

    @Test
    @DisplayName("Should schedule a TTL-based removal and then cancel it, keeping the entry")
    default void shouldScheduleTtlRemovalThenCancelIt() {
        // Arrange
        var cacheId = uniqueCache("ttl-cancel");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var cancelCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);

        // Add with a (long) scheduled removal so the timer is pending when we cancel it.
        client().addEntry(addCorr, cacheId, "k1", "v1", TTL_SCHEDULED);
        awaitCommandSuccess(addCorr);

        // Act: cancel the pending removal.
        client().cancelItemRemoval(cancelCorr, cacheId, "k1");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(cancelCorr));

        // Assert: the cancel succeeded (a removal was pending) and the entry survives.
        assertEquals(OperationStatus.SUCCESS, listener().commandResponses.get(cancelCorr).status());
        assertEquals(Map.of("k1", "v1"), fetchEntries(cacheId));
    }

    @Test
    @DisplayName("Should report UNKNOWN_KEY when cancelling a removal that was never scheduled")
    default void shouldReportUnknownKeyWhenNoRemovalScheduled() {
        // Arrange
        var cacheId = uniqueCache("cancel-none");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var cancelCorr = correlationId();

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        // Add without a ttl, so no removal timer is scheduled.
        client().addEntry(addCorr, cacheId, "k1", "v1", TTL_NONE);
        awaitCommandSuccess(addCorr);

        // Act
        client().cancelItemRemoval(cancelCorr, cacheId, "k1");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(cancelCorr));

        // Assert
        assertEquals(OperationStatus.UNKNOWN_KEY, listener().commandResponses.get(cancelCorr).status(),
                "cancelling a removal that was never scheduled should report UNKNOWN_KEY");
    }

    @Test
    @DisplayName("Should schedule a TTL-based counter removal and then cancel it, keeping the counter")
    default void shouldScheduleCounterTtlRemovalThenCancelIt() {
        // Arrange
        var cacheId = uniqueCache("counter-ttl-cancel");
        var createCorr = correlationId();
        var addCorr = correlationId();
        var cancelCorr = correlationId();
        var getCorr = correlationId();

        client().createCounterCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        // Add with a (long) scheduled removal so the timer is pending when we cancel it.
        client().addCounterEntry(addCorr, cacheId, "hits", 5L, TTL_SCHEDULED);
        awaitCommandSuccess(addCorr);

        // Act
        client().cancelCounterItemRemoval(cancelCorr, cacheId, "hits");
        awaitCommandSuccess(cancelCorr);

        // Assert: the counter survives because its scheduled removal was cancelled.
        client().getCounterEntry(getCorr, cacheId, "hits");
        await().atMost(30, SECONDS).until(() -> listener().commandResponses.containsKey(getCorr));
        assertEquals("5", listener().commandResponses.get(getCorr).value());
    }

    @Test
    @DisplayName("Should list all pending timers across caches and counter caches with their type, target and deadline")
    default void shouldGetAllTimers() {
        // Arrange: a cache entry and a counter entry, each with a (long) scheduled removal so both timers are pending.
        var cacheId = uniqueCache("timers-cache");
        var counterCacheId = uniqueCache("timers-counter");
        var createCacheCorr = correlationId();
        var addEntryCorr = correlationId();
        var createCounterCorr = correlationId();
        var addCounterCorr = correlationId();
        var timersCorr = correlationId();

        client().createCache(createCacheCorr, cacheId);
        awaitCommandSuccess(createCacheCorr);
        client().addEntry(addEntryCorr, cacheId, "k1", "v1", TTL_SCHEDULED);
        awaitCommandSuccess(addEntryCorr);

        client().createCounterCache(createCounterCorr, counterCacheId);
        awaitCommandSuccess(createCounterCorr);
        client().addCounterEntry(addCounterCorr, counterCacheId, "hits", 5L, TTL_SCHEDULED);
        awaitCommandSuccess(addCounterCorr);

        // Act
        client().getTimers(timersCorr);
        await().atMost(30, SECONDS).until(() -> listener().timersComplete.containsKey(timersCorr));

        // Assert: both timers are listed, each tagged with the right type, target and a real deadline.
        var timers = listener().timersAccumulated.get(timersCorr);
        assertTrue(timers.stream().anyMatch(t -> "CACHE".equals(t.timerType())
                        && cacheId.equals(t.cacheId()) && "k1".equals(t.key()) && t.deadline() > 0),
                "expected a CACHE timer for the scheduled cache entry removal");
        assertTrue(timers.stream().anyMatch(t -> "COUNTER".equals(t.timerType())
                        && counterCacheId.equals(t.cacheId()) && "hits".equals(t.key()) && t.deadline() > 0),
                "expected a COUNTER timer for the scheduled counter removal");
    }

    @Test
    @DisplayName("Should return all timers accumulated across multiple batches when more than one batch is needed")
    default void shouldReturnAllTimersAcrossMultipleBatches() {
        // Arrange - schedule more timers than fit in a single 100-entry batch so the result spans multiple frames.
        var cacheId = uniqueCache("timers-batched");
        var createCorr = correlationId();
        var timersCorr = correlationId();
        int timerCount = 150;

        client().createCache(createCorr, cacheId);
        awaitCommandSuccess(createCorr);
        for (int i = 0; i < timerCount; i++) {
            var addCorr = correlationId();
            client().addEntry(addCorr, cacheId, "k" + i, "v" + i, TTL_SCHEDULED);
            awaitCommandSuccess(addCorr);
        }

        // Act
        client().getTimers(timersCorr);
        await().atMost(30, SECONDS).until(() -> listener().timersComplete.containsKey(timersCorr));

        // Assert - every scheduled timer for our cache is present, so nothing was dropped across batch boundaries.
        var ourTimers = listener().timersAccumulated.get(timersCorr).stream()
                .filter(t -> cacheId.equals(t.cacheId()))
                .toList();
        assertEquals(timerCount, ourTimers.size(),
                "expected all " + timerCount + " timers for the cache to be accumulated across batches");
        Set<String> keys = ourTimers.stream().map(GatewayTimer::key).collect(Collectors.toSet());
        assertEquals(timerCount, keys.size(), "expected every timer key to be distinct and present");
    }
}
