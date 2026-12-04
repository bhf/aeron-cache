package com.bhf.aeroncache.application.ephemeral;

import com.bhf.aeroncache.annotations.HappyPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EphemeralTimerServiceTest {

    private static final long START_TIME = 0L;
    private static final long TICK_RESOLUTION = 1L;
    private static final int TICKS_PER_WHEEL = 256;

    private RecordingExpiryHandler expiryHandler;
    private EphemeralTimerService sut;

    @BeforeEach
    void setUp() {
        expiryHandler = new RecordingExpiryHandler();
        sut = new EphemeralTimerService(expiryHandler, TimeUnit.MILLISECONDS, START_TIME, TICK_RESOLUTION,
                TICKS_PER_WHEEL);
    }

    @Test
    @HappyPath
    @DisplayName("Should fire the expiry handler with the correlation id once a scheduled timer's deadline passes")
    void shouldFireScheduledTimerOnceDeadlinePasses() {
        // Arrange
        long correlationId = 42L;
        long deadline = 100L;

        // Act - poll before the deadline, then poll comfortably past it. The timer wheel fires a timer a
        // tick or two after its deadline once polled with a later time, as it is in steady-state operation.
        boolean scheduled = sut.scheduleTimer(correlationId, deadline);
        int firedBeforeDeadline = sut.poll(deadline - 1);
        int firedAfterDeadline = sut.poll(deadline + 50);

        // Assert
        assertTrue(scheduled, "scheduleTimer should always report success");
        assertEquals(0, firedBeforeDeadline, "no timer should fire before its deadline");
        assertEquals(1, firedAfterDeadline, "the timer should fire once its deadline has passed");
        assertEquals(List.of(correlationId), expiryHandler.firedCorrelationIds);
    }

    @Test
    @DisplayName("Should not fire a timer that has been cancelled")
    void shouldNotFireCancelledTimer() {
        // Arrange
        long correlationId = 7L;
        long deadline = 50L;
        sut.scheduleTimer(correlationId, deadline);

        // Act
        boolean cancelled = sut.cancelTimer(correlationId);
        int fired = sut.poll(deadline + 10);

        // Assert
        assertTrue(cancelled, "cancelTimer should report success for a scheduled timer");
        assertEquals(0, fired, "a cancelled timer must never fire");
        assertTrue(expiryHandler.firedCorrelationIds.isEmpty());
    }

    @Test
    @DisplayName("Should report failure when cancelling a timer that was never scheduled")
    void shouldReportFailureCancellingUnknownTimer() {
        // Act
        boolean cancelled = sut.cancelTimer(999L);

        // Assert
        assertFalse(cancelled, "cancelling an unknown correlation id should return false");
    }

    @Test
    @DisplayName("Should replace the previous timer when a correlation id is rescheduled")
    void shouldReplaceTimerOnReschedule() {
        // Arrange
        long correlationId = 3L;
        long firstDeadline = 100L;
        long secondDeadline = 300L;
        sut.scheduleTimer(correlationId, firstDeadline);

        // Act - reschedule the same correlation id to a later deadline, then poll past the original
        // deadline but before the new one, and finally comfortably past the new deadline.
        sut.scheduleTimer(correlationId, secondDeadline);
        int firedPastOriginalDeadline = sut.poll(firstDeadline + 50);
        int firedPastNewDeadline = sut.poll(secondDeadline + 50);

        // Assert - the original timer was replaced, so nothing fires at the old deadline and the timer
        // fires exactly once at the new deadline.
        assertEquals(0, firedPastOriginalDeadline, "the replaced timer must not fire at its original deadline");
        assertEquals(1, firedPastNewDeadline, "the rescheduled timer should fire at its new deadline");
        assertEquals(List.of(correlationId), expiryHandler.firedCorrelationIds);
    }

    @Test
    @DisplayName("Should fire every due timer and report the expired count when several are scheduled")
    void shouldFireAllDueTimers() {
        // Arrange
        sut.scheduleTimer(1L, 10L);
        sut.scheduleTimer(2L, 20L);
        sut.scheduleTimer(3L, 30L);

        // Act
        int fired = sut.poll(100L);

        // Assert
        assertEquals(3, fired, "all three due timers should fire in a single poll");
        assertEquals(3, expiryHandler.firedCorrelationIds.size());
        assertTrue(expiryHandler.firedCorrelationIds.containsAll(List.of(1L, 2L, 3L)));
    }

    @Test
    @DisplayName("Should allow a correlation id to be rescheduled after it has fired")
    void shouldAllowReschedulingAfterFiring() {
        // Arrange
        long correlationId = 5L;
        sut.scheduleTimer(correlationId, 10L);
        sut.poll(20L);

        // Act - schedule the same correlation id again now that the first timer has fired.
        boolean rescheduled = sut.scheduleTimer(correlationId, 100L);
        int fired = sut.poll(200L);

        // Assert
        assertTrue(rescheduled);
        assertEquals(1, fired, "the newly scheduled timer should fire");
        assertEquals(List.of(correlationId, correlationId), expiryHandler.firedCorrelationIds,
                "the correlation id should have fired once per schedule");
    }

    @Test
    @DisplayName("Should construct with the default-resolution constructor and still schedule and fire timers")
    void shouldFireWithDefaultConstructor() {
        // Arrange - the single-arg constructor seeds the wheel from the current wall clock, so schedule
        // relative to that and poll far enough ahead to guarantee the deadline has elapsed.
        RecordingExpiryHandler handler = new RecordingExpiryHandler();
        EphemeralTimerService defaultService = new EphemeralTimerService(handler);
        long now = System.currentTimeMillis();

        // Act
        defaultService.scheduleTimer(11L, now + 10L);
        int fired = defaultService.poll(now + 1_000L);

        // Assert
        assertEquals(1, fired);
        assertEquals(List.of(11L), handler.firedCorrelationIds);
    }

    private static final class RecordingExpiryHandler implements EphemeralTimerService.ExpiryHandler {
        final List<Long> firedCorrelationIds = new ArrayList<>();

        @Override
        public void onTimerEvent(long correlationId, long now) {
            firedCorrelationIds.add(correlationId);
        }
    }
}
