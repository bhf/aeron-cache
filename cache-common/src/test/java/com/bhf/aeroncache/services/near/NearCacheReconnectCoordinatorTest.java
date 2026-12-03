package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.AeronCache;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NearCacheReconnectCoordinatorTest {

    private static final long TIMEOUT_MS = 30_000L;

    private final AeronCache cluster = mock(AeronCache.class);
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    /** Records the latest value passed to the ready callback. */
    private final AtomicReference<Boolean> lastReady = new AtomicReference<>();

    private NearCacheReconnectCoordinator coordinatorWith(NearCacheReprimer... reprimers) {
        return new NearCacheReconnectCoordinator(List.of(reprimers), lastReady::set, TIMEOUT_MS, scheduler);
    }

    private static NearCacheReprimer enabledReprimer(Set<String> warm) {
        var reprimer = mock(NearCacheReprimer.class);
        when(reprimer.isNearCacheEnabled()).thenReturn(true);
        when(reprimer.warmNearCaches()).thenReturn(warm);
        when(reprimer.reprimeNearCache(any(), any(), any())).thenReturn(true);
        return reprimer;
    }

    @Test
    void firstConnectMarksReadyImmediatelyWithoutReprime() {
        // Arrange
        var reprimer = enabledReprimer(Set.of("A"));
        var coordinator = coordinatorWith(reprimer);

        // Act: a connect with no prior disconnect (nothing remembered as warm).
        coordinator.onConnectionChanged(cluster, true);

        // Assert
        assertTrue(lastReady.get(), "first connect should mark ready");
        verify(reprimer, never()).reprimeNearCache(any(), any(), any());
        verify(reprimer, never()).clearNearCacheState();
    }

    @Test
    void disconnectClearsNearCacheAndMarksNotReady() {
        // Arrange
        var reprimer = enabledReprimer(Set.of("A", "B"));
        var coordinator = coordinatorWith(reprimer);

        // Act
        coordinator.onConnectionChanged(cluster, false);

        // Assert
        assertEquals(Boolean.FALSE, lastReady.get(), "disconnect should mark not ready");
        verify(reprimer).clearNearCacheState();
    }

    @Test
    void reconnectHoldsNotReadyUntilEveryReprimeCompletes() {
        // Arrange: a disconnect remembers A and B as warm, then they are re-primed on reconnect.
        var reprimer = enabledReprimer(Set.of("A", "B"));
        var coordinator = coordinatorWith(reprimer);
        coordinator.onConnectionChanged(cluster, false);

        // Act: reconnect kicks off the re-primes; capture their completion callbacks.
        coordinator.onConnectionChanged(cluster, true);

        var onComplete = ArgumentCaptor.forClass(Runnable.class);
        verify(reprimer).reprimeNearCache(eq(cluster), eq("A"), onComplete.capture());
        verify(reprimer).reprimeNearCache(eq(cluster), eq("B"), onComplete.capture());

        // Assert: still not ready after the disconnect; the reconnect must not have flipped it true yet.
        assertEquals(Boolean.FALSE, lastReady.get(), "should remain not ready while re-hydration is pending");

        // Act + Assert: readiness is granted only once the LAST re-prime completes.
        onComplete.getAllValues().get(0).run();
        assertEquals(Boolean.FALSE, lastReady.get(), "one of two re-primes complete - still not ready");
        onComplete.getAllValues().get(1).run();
        assertTrue(lastReady.get(), "all re-primes complete - now ready");
    }

    @Test
    void reconnectTimeoutMarksReadyWhenReprimesNeverComplete() {
        // Arrange
        var reprimer = enabledReprimer(Set.of("A"));
        var coordinator = coordinatorWith(reprimer);
        coordinator.onConnectionChanged(cluster, false);

        // Act: reconnect schedules a timeout; capture and fire it without completing the re-prime.
        coordinator.onConnectionChanged(cluster, true);
        var timeout = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(timeout.capture(), eq(TIMEOUT_MS), eq(TimeUnit.MILLISECONDS));
        assertEquals(Boolean.FALSE, lastReady.get(), "not ready before the timeout fires");
        timeout.getValue().run();

        // Assert
        assertTrue(lastReady.get(), "timeout fallback should mark ready");
    }

    @Test
    void staleCompletionFromSupersededGenerationDoesNotMarkReady() {
        // Arrange: disconnect + reconnect (generation 1), capturing the re-prime completion but not firing it.
        var reprimer = enabledReprimer(Set.of("A"));
        var coordinator = coordinatorWith(reprimer);
        coordinator.onConnectionChanged(cluster, false);
        coordinator.onConnectionChanged(cluster, true);
        var onComplete = ArgumentCaptor.forClass(Runnable.class);
        verify(reprimer).reprimeNearCache(eq(cluster), eq("A"), onComplete.capture());

        // A second disconnect supersedes that reconnect's generation.
        coordinator.onConnectionChanged(cluster, false);
        assertEquals(Boolean.FALSE, lastReady.get());

        // Act: the stale completion from the superseded generation fires.
        onComplete.getValue().run();

        // Assert: it must not resurrect readiness for a generation that is no longer current.
        assertEquals(Boolean.FALSE, lastReady.get(), "stale completion must not mark ready");
    }

    @Test
    void nearCacheDisabledReprimerIsIgnored() {
        // Arrange
        var reprimer = mock(NearCacheReprimer.class);
        when(reprimer.isNearCacheEnabled()).thenReturn(false);
        var coordinator = coordinatorWith(reprimer);

        // Act: disconnect then reconnect.
        coordinator.onConnectionChanged(cluster, false);
        assertEquals(Boolean.FALSE, lastReady.get());
        coordinator.onConnectionChanged(cluster, true);

        // Assert: a disabled near cache is never cleared or re-primed, and reconnect is ready at once.
        verify(reprimer, never()).clearNearCacheState();
        verify(reprimer, never()).reprimeNearCache(any(), any(), any());
        assertTrue(lastReady.get());
    }

    @Test
    void reconnectWithNullClusterMarksReadyWithoutReprime() {
        // Arrange: warm caches were remembered on disconnect, but the cluster handle is not yet available.
        var reprimer = enabledReprimer(Set.of("A"));
        var coordinator = coordinatorWith(reprimer);
        coordinator.onConnectionChanged(cluster, false);

        // Act
        coordinator.onConnectionChanged(null, true);

        // Assert: cannot re-prime without a cluster, so fall back to ready rather than wedging.
        assertTrue(lastReady.get());
        verify(reprimer, never()).reprimeNearCache(any(), any(), any());
        assertNull(lastScheduledIsAbsent());
    }

    /** No timeout should have been scheduled when there was nothing to re-prime. */
    private Object lastScheduledIsAbsent() {
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any());
        return null;
    }
}
