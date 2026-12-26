package com.bhf.aeroncache.profiling;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The workload preset a profile drives, selected with {@code -Pprofile.workload}. Each preset isolates one
 * family of operations so the captured JFR is dominated by that path. Which targets implement which preset is
 * declared in {@code operation-profiling/targets.json} (see {@link ProfileScenario}).
 */
public enum Workload {

    /** Single-key reads and writes ({@code getEntry} / {@code addEntry}), mixed by {@code profile.readRatio}. */
    KV_POINT(true),

    /** Single-key write lifecycle per key: add, patch (JSON merge patch), patch, remove. */
    KV_WRITES(false),

    /**
     * Timed entries: add with a long TTL, cancel its scheduled removal, then add with the short
     * {@code profile.ttlMillis} TTL whose timer fires and removes the entry.
     */
    TTL(false),

    /**
     * Counter lifecycle per key: add (initial value), increment, increment, decrement, set, remove. On the
     * subscribe-only streaming gateways the same lifecycle is driven through the mutation gateway while readers
     * subscribe to the counter streams, so it profiles counter fan-out instead.
     */
    COUNTERS(false),

    /**
     * Counter point operations: one seed wave adds every counter, then each operation is a counter get or an
     * increment, mixed by {@code profile.readRatio}.
     */
    COUNTER_POINT(true),

    /**
     * Timed counters, mirroring {@link #TTL}: add a counter with a long TTL, cancel its scheduled removal, then add
     * it with the short {@code profile.ttlMillis} TTL whose timer fires and removes it.
     */
    COUNTER_TTL(false),

    /**
     * Range reads over seeded state: get all entries, alternating key-value caches and counter caches. Every
     * cache is first seeded with {@code profile.keySpace} entries of {@code profile.valueSizeBytes} values.
     */
    RANGE_READS(false),

    /** Content hash over seeded state: get hash, alternating key-value caches and counter caches. */
    HASH(false),

    /**
     * Admin reads over seeded state: cache stats, counter stats, pending timers, list caches, list counter
     * caches. The seeded key-value entries carry a long TTL so the timers listing has real timers to return.
     */
    ADMIN_READS(false),

    /**
     * Bulk (atomic batch) requests of {@code profile.bulkSize} operations each, mixing key-value and counter
     * operations in one batch: add item, get item, increment counter, get counter, walking the slots. Every key
     * and counter is seeded first, so each operation succeeds whatever order the batches arrive in.
     */
    BULK(false),

    /**
     * Subscriptions with a snapshot over seeded state: every key is seeded first, then each cache is repeatedly
     * subscribed with a snapshot (whole cache, FULL mode) and unsubscribed again.
     */
    SUB_SNAPSHOT(false),

    /** Subscription churn: each cache is repeatedly subscribed (no snapshot) and unsubscribed. */
    SUB_CHURN(false),

    /**
     * Cache lifecycle churn: each cache is created, written, cleared, written and deleted, over
     * {@code cacheCount x keySpace} caches of the preset's own.
     */
    CACHE_LIFECYCLE(false),

    /**
     * Writes fanned out to subscribers: whole-cache subscriptions are opened and write-only load is driven, so
     * the capture reflects the streaming/subscription push path.
     */
    STREAM_FANOUT(false);

    private final boolean mixesReads;

    Workload(boolean mixesReads) {
        this.mixesReads = mixesReads;
    }

    /** Whether this preset operates on counter caches (so drivers create counter caches for it). */
    public boolean usesCounterCaches() {
        return this == COUNTERS || this == COUNTER_POINT || this == COUNTER_TTL || seedsKeysAndCounters();
    }

    /** Whether this preset operates on key-value caches (so drivers create key-value caches for it). */
    public boolean usesKeyValueCaches() {
        return this != COUNTERS && this != COUNTER_POINT && this != COUNTER_TTL && this != CACHE_LIFECYCLE;
    }

    /** Whether this preset only reads state that a seed wrote first (range reads, hash, admin reads). */
    public boolean readsSeededState() {
        return this == RANGE_READS || this == HASH || this == ADMIN_READS;
    }

    /** Whether this preset repeatedly subscribes to and unsubscribes from each cache. */
    public boolean churnsSubscriptions() {
        return this == SUB_SNAPSHOT || this == SUB_CHURN;
    }

    /** Whether this preset first seeds every slot with both a key-value entry and a counter. */
    public boolean seedsKeysAndCounters() {
        return readsSeededState() || this == BULK;
    }

    /** Whether this preset schedules expiring TTLs (so {@code profile.ttlMillis} belongs in its report). */
    public boolean usesTtl() {
        return this == TTL || this == COUNTER_TTL;
    }

    /** Whether {@code profile.readRatio} shapes this preset's load (and so belongs in its report). */
    public boolean mixesReads() {
        return mixesReads;
    }

    /** Parse a preset name, case-insensitively, failing with the list of valid names. */
    public static Workload parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown profile.workload '" + raw + "'; expected one of "
                    + Arrays.stream(values()).map(Enum::name).collect(Collectors.joining(", ")), e);
        }
    }
}
