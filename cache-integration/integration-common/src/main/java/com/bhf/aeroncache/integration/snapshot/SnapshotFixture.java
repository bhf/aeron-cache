package com.bhf.aeroncache.integration.snapshot;

import java.util.List;

/**
 * The single source of truth for the caches, keys and values that the snapshot backward
 * compatibility harness seeds and later asserts.
 *
 * <p>Both the capture side (which seeds a running cluster and snapshots it into a release
 * artifact) and the restore side (which boots a newer binary against an older artifact and
 * asserts recovery) reference this fixture, so the two can never drift.
 *
 * <p>The {@link #VERSION} is written into the artifact manifest. If entries are ever added, bump
 * the version; the restore side only asserts entries that existed at the artifact's fixture
 * version, so newer harness code can still validate older artifacts.
 *
 * <p>The entries span serialization edge cases, including a 64 KB value that spans many snapshot fragments
 * and guards {@code MapCacheManager.loadSnapshot}'s FragmentAssembler. Counter caches are seeded alongside
 * regular ones to exercise the manager boundary: the regular-cache loader must stop at its own end marker and
 * leave the counter records to the counters manager. The set of caches is explicit so it is itself part of
 * the asserted contract.
 */
public final class SnapshotFixture {

    public static final int VERSION = 3;

    /** A single seeded cache entry against the standard cache API. */
    public record Entry(String cacheId, String key, String value, int sinceFixtureVersion) {
        public Entry(String cacheId, String key, String value) {
            this(cacheId, key, value, 1);
        }
    }

    /** A single seeded entry against the counters cache API. */
    public record CounterEntry(String cacheId, String key, long value, int sinceFixtureVersion) {
    }

    public static final String CACHE_A = "regression-cache-a";
    public static final String CACHE_B = "regression-cache-b";

    public static final String COUNTER_CACHE_A = "regression-counters-a";
    public static final String COUNTER_CACHE_B = "regression-counters-b";

    public static final List<String> CACHES = List.of(CACHE_A, CACHE_B);

    public static final List<String> COUNTER_CACHES = List.of(COUNTER_CACHE_A, COUNTER_CACHE_B);

    public static final List<Entry> ENTRIES = List.of(
            new Entry(CACHE_A, "alpha", "one"),
            new Entry(CACHE_A, "beta", "two"),
            new Entry(CACHE_A, "unicode", "façade-Ω-値"),
            new Entry(CACHE_B, "gamma", "three"),
            new Entry(CACHE_B, "medium", "m".repeat(256)),
            new Entry(CACHE_B, "large", "x".repeat(65536), 2)
    );

    public static final List<CounterEntry> COUNTER_ENTRIES = List.of(
            new CounterEntry(COUNTER_CACHE_A, "hits", 42L, 3),
            new CounterEntry(COUNTER_CACHE_A, "misses", 7L, 3),
            new CounterEntry(COUNTER_CACHE_B, "total", 1_000_000L, 3)
    );

    /** Regular-cache entries that existed at or before the given artifact fixture version. */
    public static List<Entry> entriesFor(int artifactFixtureVersion) {
        return ENTRIES.stream()
                .filter(e -> e.sinceFixtureVersion() <= artifactFixtureVersion)
                .toList();
    }

    /** Counter entries that existed at or before the given artifact fixture version. */
    public static List<CounterEntry> counterEntriesFor(int artifactFixtureVersion) {
        return COUNTER_ENTRIES.stream()
                .filter(e -> e.sinceFixtureVersion() <= artifactFixtureVersion)
                .toList();
    }

    /** Counter caches that existed at or before the given artifact fixture version. */
    public static List<String> counterCachesFor(int artifactFixtureVersion) {
        return artifactFixtureVersion >= 3 ? COUNTER_CACHES : List.of();
    }

    private SnapshotFixture() {
    }
}
