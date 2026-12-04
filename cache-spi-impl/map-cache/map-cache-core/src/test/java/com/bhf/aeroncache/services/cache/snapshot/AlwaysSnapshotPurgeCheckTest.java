package com.bhf.aeroncache.services.cache.snapshot;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("AlwaysSnapshotPurgeCheck")
class AlwaysSnapshotPurgeCheckTest {

    private final AlwaysSnapshotPurgeCheck check = new AlwaysSnapshotPurgeCheck(Duration.ofMinutes(5));

    @Test
    @DisplayName("always decides to proceed")
    void alwaysProceeds() {
        var decision = check.evaluate();

        assertTrue(decision.proceed());
    }

    @Test
    @DisplayName("schedules at the configured rate")
    void schedulesAtConfiguredRate() {
        assertEquals(Duration.ofMinutes(5), check.getScheduleRate());
    }
}
