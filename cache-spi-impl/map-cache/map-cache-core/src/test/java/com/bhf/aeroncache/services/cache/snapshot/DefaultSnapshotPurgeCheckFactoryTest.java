package com.bhf.aeroncache.services.cache.snapshot;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@DisplayName("DefaultSnapshotPurgeCheckFactory")
class DefaultSnapshotPurgeCheckFactoryTest {

    private final DefaultSnapshotPurgeCheckFactory factory = new DefaultSnapshotPurgeCheckFactory();

    private SnapshotPurgeCheck create(SnapshotCheckStrategy strategy) {
        return factory.create(strategy, Duration.ofSeconds(1), Duration.ofMinutes(5),
                100L, 1_024L, null, null, null);
    }

    @Test
    @DisplayName("CACHE_STATE_CHANGE builds a state-change check polling at the poll interval")
    void buildsStateChangeCheck() {
        var check = create(SnapshotCheckStrategy.CACHE_STATE_CHANGE);

        assertInstanceOf(CacheStateChangeSnapshotPurgeCheck.class, check);
        assertEquals(Duration.ofSeconds(1), check.getScheduleRate());
    }

    @Test
    @DisplayName("RECORDING_GROWTH builds a recording-growth check")
    void buildsRecordingGrowthCheck() {
        var check = create(SnapshotCheckStrategy.RECORDING_GROWTH);

        assertInstanceOf(RecordingGrowthSnapshotPurgeCheck.class, check);
    }

    @Test
    @DisplayName("ALWAYS builds an always check scheduled at the snapshot interval")
    void buildsAlwaysCheck() {
        var check = create(SnapshotCheckStrategy.ALWAYS);

        assertInstanceOf(AlwaysSnapshotPurgeCheck.class, check);
        assertEquals(Duration.ofMinutes(5), check.getScheduleRate());
    }
}
