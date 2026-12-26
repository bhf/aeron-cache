package com.bhf.aeroncache.profiling.load;

import com.bhf.aeroncache.profiling.ProfileScenario;
import com.bhf.aeroncache.profiling.Workload;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Transport-neutral plan of which single-key operation a profile issues at each sequence number, so every
 * load driver (Aeron binary, HTTP, bidi WS) drives exactly the same operation mix for a preset and only maps each
 * {@link Op} onto its own transport.
 * <p>
 * Lifecycle presets walk every (cache, key) slot through a fixed per-key lifecycle in <em>waves</em>: each step of
 * the lifecycle is applied to every slot before the next step starts. A wave is {@code cacheCount x keySpace}
 * operations apart from the previous step on the same key, so even with several driving connections an operation
 * cannot overtake its predecessor on the same key, and the expected outcome of every operation is SUCCESS:
 * <ul>
 *   <li>{@link Workload#KV_WRITES}: add, patch, patch, remove.</li>
 *   <li>{@link Workload#TTL}: add with a long TTL, cancel its scheduled removal, add with the short
 *       {@code profile.ttlMillis} TTL whose timer then fires and removes the entry. This exercises timer
 *       scheduling, cancellation and expiry. Keep {@code ttlMillis} below the wave duration
 *       ({@code cacheCount x keySpace / rate}) so the expiry lands before the slot's next long-TTL add.</li>
 *   <li>{@link Workload#COUNTERS}: add a counter (initial value), increment, increment, decrement, set, remove.
 *       Counter operations target counter caches, which live in their own namespace, so drivers create counter
 *       caches under the usual cache ids for this preset.</li>
 *   <li>{@link Workload#COUNTER_TTL}: as {@link Workload#TTL}, on counters.</li>
 * </ul>
 * {@link Workload#COUNTER_POINT} seeds with one wave of counter adds (so increments and gets find their counter),
 * then each operation is a random counter get or increment by {@code readRatio} over the same slot walk.
 * The seeded-state read presets ({@link Workload#RANGE_READS}, {@link Workload#HASH}, {@link Workload#ADMIN_READS})
 * seed one wave of key-value adds (long-TTL adds for admin reads, so pending timers exist) and one wave of counter
 * adds, then issue only reads: whole-cache reads cycle the caches, alternating key-value and counter caches; admin
 * reads cycle stats, counter stats, timers, list caches and list counter caches.
 * {@link Workload#BULK} seeds the same way, then every operation is one {@link Op#BULK} request whose
 * {@code bulkSize} steps ({@link #bulkSteps}) walk the slots, giving each slot an add item, get item, increment
 * counter and get counter in turn.
 * {@link Workload#CACHE_LIFECYCLE} walks every slot as its own cache through create, add, clear, add, delete.
 * The subscription presets alternate waves over the caches: one subscribes every cache (with a snapshot over seeded
 * state for {@link Workload#SUB_SNAPSHOT}), the next unsubscribes them; see {@link #connectionIndex}.
 * {@link Workload#STREAM_FANOUT} has a schedule only for counter fan-out ({@code profile.fanoutEntity=COUNTERS}): one
 * wave of counter adds as the seed, then increments over the slot walk, each of which fans out to the counter
 * subscribers. (Key-value fan-out is driven by each target's own write loop.)
 * {@link Workload#KV_POINT} keeps its historical shape: a random read/write mix by {@code readRatio}, cycling
 * caches and keys independently.
 */
public final class KeyOpSchedule {

    /** The single-key operations a profile can issue. */
    public enum Op {
        GET,
        /** Plain add, no TTL. */
        ADD,
        /** Add whose scheduled removal is cancelled by the following {@link #CANCEL_REMOVAL}. */
        ADD_HELD,
        /** Cancel the scheduled removal set up by {@link #ADD_HELD}. */
        CANCEL_REMOVAL,
        /** Add with the short TTL; its timer fires and removes the entry. */
        ADD_EXPIRING,
        PATCH,
        REMOVE,
        /** Add a counter with an initial value ({@link #counterValue}). */
        COUNTER_ADD,
        /** Increment a counter by {@link #COUNTER_DELTA}. */
        INCREMENT,
        /** Decrement a counter by {@link #COUNTER_DELTA}. */
        DECREMENT,
        /** Set a counter to {@link #counterValue}. */
        COUNTER_SET,
        /** Remove a counter. */
        COUNTER_REMOVE,
        /** Read a counter. */
        COUNTER_GET,
        /** Counter add whose scheduled removal is cancelled by the following {@link #COUNTER_CANCEL_REMOVAL}. */
        COUNTER_ADD_HELD,
        /** Cancel the scheduled removal set up by {@link #COUNTER_ADD_HELD}. */
        COUNTER_CANCEL_REMOVAL,
        /** Counter add with the short TTL; its timer fires and removes the counter. */
        COUNTER_ADD_EXPIRING,
        /** Read every entry of a key-value cache. */
        GET_ALL,
        /** Read every entry of a counter cache. */
        COUNTER_GET_ALL,
        /** Read a key-value cache's content hash. */
        GET_HASH,
        /** Read a counter cache's content hash. */
        COUNTER_GET_HASH,
        /** Read per-cache stats for every key-value cache. */
        STATS,
        /** Read per-cache stats for every counter cache. */
        COUNTER_STATS,
        /** List pending removal timers. */
        TIMERS,
        /** List key-value caches (HTTP's dedicated route; the stats command elsewhere). */
        LIST_CACHES,
        /** List counter caches (HTTP's dedicated route; the counter stats command elsewhere). */
        LIST_COUNTER_CACHES,
        /** One bulk request of {@link #bulkSteps} (atomic batch, mixing key-value and counter operations). */
        BULK,
        /** Subscribe to a whole cache (FULL mode) without a snapshot. */
        SUBSCRIBE,
        /** Subscribe to a whole cache (FULL mode) with a snapshot of its current entries. */
        SUBSCRIBE_SNAPSHOT,
        /** Unsubscribe from a cache. Gateways send no reply, so it is not counted as an answered request. */
        UNSUBSCRIBE,
        /** Create a key-value cache. */
        CREATE_CACHE,
        /** Clear every entry of a key-value cache. */
        CLEAR_CACHE,
        /** Delete a key-value cache. */
        DELETE_CACHE;

        /** Whether the target answers this operation, so it counts against an in-flight window. */
        public boolean expectsAnswer() {
            return this != UNSUBSCRIBE;
        }

        /** Whether this is an add (with or without a TTL). */
        public boolean isAdd() {
            return this == ADD || this == ADD_HELD || this == ADD_EXPIRING;
        }

        /** Whether this operation targets a counter cache rather than a key-value cache. */
        public boolean isCounter() {
            return switch (this) {
                case COUNTER_ADD, INCREMENT, DECREMENT, COUNTER_SET, COUNTER_REMOVE, COUNTER_GET, COUNTER_ADD_HELD,
                     COUNTER_CANCEL_REMOVAL, COUNTER_ADD_EXPIRING, COUNTER_GET_ALL, COUNTER_GET_HASH, COUNTER_STATS,
                     LIST_COUNTER_CACHES -> true;
                default -> false;
            };
        }

        /** Whether this is a counter add (with or without a TTL). */
        public boolean isCounterAdd() {
            return this == COUNTER_ADD || this == COUNTER_ADD_HELD || this == COUNTER_ADD_EXPIRING;
        }
    }

    /** Amount each {@link Op#INCREMENT} / {@link Op#DECREMENT} changes a counter by. */
    public static final long COUNTER_DELTA = 1L;

    /**
     * TTL for {@link Op#ADD_HELD} / {@link Op#COUNTER_ADD_HELD}: long enough that it never fires within a profile,
     * so it is always cancelled first (TTL presets) or stays pending to be listed (admin reads).
     */
    public static final long HELD_TTL_MILLIS = 3_600_000L;

    private static final Op[] ADMIN_CYCLE = {
            Op.STATS, Op.COUNTER_STATS, Op.TIMERS, Op.LIST_CACHES, Op.LIST_COUNTER_CACHES};

    /** The per-slot operations a bulk walk gives each slot, in order. */
    private static final Op[] BULK_CYCLE = {Op.ADD, Op.GET, Op.INCREMENT, Op.COUNTER_GET};

    /** One operation inside a {@link Op#BULK} request. */
    public record BulkStep(Op op, int cacheIndex, String key, long seq) {
    }

    private static final Op[] KV_WRITES_LIFECYCLE = {Op.ADD, Op.PATCH, Op.PATCH, Op.REMOVE};
    private static final Op[] TTL_LIFECYCLE = {Op.ADD_HELD, Op.CANCEL_REMOVAL, Op.ADD_EXPIRING};
    private static final Op[] COUNTERS_LIFECYCLE = {
            Op.COUNTER_ADD, Op.INCREMENT, Op.INCREMENT, Op.DECREMENT, Op.COUNTER_SET, Op.COUNTER_REMOVE};
    private static final Op[] COUNTER_TTL_LIFECYCLE = {
            Op.COUNTER_ADD_HELD, Op.COUNTER_CANCEL_REMOVAL, Op.COUNTER_ADD_EXPIRING};
    private static final Op[] CACHE_LIFECYCLE = {
            Op.CREATE_CACHE, Op.ADD, Op.CLEAR_CACHE, Op.ADD, Op.DELETE_CACHE};

    private final Workload workload;
    private final int cacheCount;
    private final int keySpace;
    private final long slots;
    private final double readRatio;
    private final long expiringTtlMillis;
    private final Op[] lifecycle;
    private final int bulkSize;

    public KeyOpSchedule(ProfileScenario scenario) {
        this.workload = scenario.workload();
        this.cacheCount = scenario.cacheCount();
        this.keySpace = scenario.keySpace();
        this.slots = (long) cacheCount * keySpace;
        this.readRatio = scenario.readRatio();
        this.expiringTtlMillis = scenario.ttlMillis();
        this.bulkSize = scenario.bulkSize();
        this.lifecycle = switch (workload) {
            case KV_WRITES -> KV_WRITES_LIFECYCLE;
            case TTL -> TTL_LIFECYCLE;
            case COUNTERS -> COUNTERS_LIFECYCLE;
            case COUNTER_TTL -> COUNTER_TTL_LIFECYCLE;
            case CACHE_LIFECYCLE -> CACHE_LIFECYCLE;
            case KV_POINT, COUNTER_POINT, RANGE_READS, HASH, ADMIN_READS, BULK, SUB_SNAPSHOT, SUB_CHURN, STREAM_FANOUT -> null;
            default -> throw new IllegalArgumentException("No single-key schedule for workload " + workload);
        };
    }

    /** The operation to issue at sequence number {@code seq}. */
    public Op op(long seq) {
        if (workload == Workload.KV_POINT) {
            return ThreadLocalRandom.current().nextDouble() < readRatio ? Op.GET : Op.ADD;
        }
        if (workload == Workload.STREAM_FANOUT) {
            // Counter fan-out: every write is an increment, so every one fans out to the counter subscribers.
            return seq < slots ? Op.COUNTER_ADD : Op.INCREMENT;
        }
        if (workload == Workload.COUNTER_POINT) {
            if (seq < slots) {
                return Op.COUNTER_ADD;
            }
            return ThreadLocalRandom.current().nextDouble() < readRatio ? Op.COUNTER_GET : Op.INCREMENT;
        }
        if (workload.churnsSubscriptions()) {
            var seed = seedOps();
            if (seq < seed) {
                return Op.ADD;
            }
            // A wave subscribes every cache, the next unsubscribes them, on the cache's own connection.
            if (((seq - seed) / cacheCount) % 2 == 0) {
                return workload == Workload.SUB_SNAPSHOT ? Op.SUBSCRIBE_SNAPSHOT : Op.SUBSCRIBE;
            }
            return Op.UNSUBSCRIBE;
        }
        if (workload.seedsKeysAndCounters()) {
            if (seq < slots) {
                return workload == Workload.ADMIN_READS ? Op.ADD_HELD : Op.ADD;
            }
            if (seq < 2 * slots) {
                return Op.COUNTER_ADD;
            }
            if (workload == Workload.BULK) {
                return Op.BULK;
            }
            var read = seq - 2 * slots;
            var keyValueTurn = (read / cacheCount) % 2 == 0;
            return switch (workload) {
                case RANGE_READS -> keyValueTurn ? Op.GET_ALL : Op.COUNTER_GET_ALL;
                case HASH -> keyValueTurn ? Op.GET_HASH : Op.COUNTER_GET_HASH;
                default -> ADMIN_CYCLE[(int) (read % ADMIN_CYCLE.length)];
            };
        }
        return lifecycle[(int) ((seq / slots) % lifecycle.length)];
    }

    /** Index of the cache the operation at {@code seq} targets. */
    public int cacheIndex(long seq) {
        if (workload == Workload.CACHE_LIFECYCLE) {
            // Every slot is its own cache, created and deleted by the lifecycle.
            return (int) (seq % slots);
        }
        return workload == Workload.KV_POINT ? (int) (seq % cacheCount) : (int) ((seq % slots) % cacheCount);
    }

    /**
     * Which of {@code connections} should issue the operation at {@code seq}: round-robin, except for subscription
     * churn, where a subscription belongs to its session, so a cache's subscribe and unsubscribe share a connection.
     */
    public int connectionIndex(long seq, int connections) {
        return (int) ((workload.churnsSubscriptions() ? cacheIndex(seq) : seq) % connections);
    }

    /** Key the operation at {@code seq} targets. */
    public String key(long seq) {
        return "k" + (workload == Workload.KV_POINT ? seq % keySpace : (seq % slots) / cacheCount);
    }

    /**
     * How many leading operations are a seed that must be issued before any other operation: for
     * {@link Workload#COUNTER_POINT}, one counter add per slot, because a counter must exist before it can be
     * incremented or read; for the seeded-state read presets, one key-value add and one counter add per slot.
     * Drivers issue the seed in full on their first drive call, whatever the window length.
     */
    public long seedOps() {
        if (workload == Workload.COUNTER_POINT || workload == Workload.SUB_SNAPSHOT || workload == Workload.STREAM_FANOUT) {
            return slots;
        }
        return workload.seedsKeysAndCounters() ? 2 * slots : 0;
    }

    /**
     * The operations inside the {@link Op#BULK} request at {@code seq}: {@code bulkSize} consecutive steps of a walk
     * that gives every slot {@link #BULK_CYCLE} in turn. Each step's {@code seq} is unique across the run, for
     * values that change on every write and per-operation request ids.
     */
    public List<BulkStep> bulkSteps(long seq) {
        var first = (seq - seedOps()) * bulkSize;
        var steps = new ArrayList<BulkStep>(bulkSize);
        for (int i = 0; i < bulkSize; i++) {
            var step = first + i;
            var slot = (step / BULK_CYCLE.length) % slots;
            steps.add(new BulkStep(BULK_CYCLE[(int) (step % BULK_CYCLE.length)], (int) (slot % cacheCount),
                    "k" + slot / cacheCount, step));
        }
        return steps;
    }

    /** Number of (cache, key) slots a lifecycle wave covers: {@code cacheCount x keySpace}. */
    public long slots() {
        return slots;
    }

    /**
     * The first sequence number at or after {@code seq} that ends a complete wave of {@code op}, so issuing every
     * operation up to (excluding) it leaves {@code op} as the last operation applied to every slot. Only
     * meaningful for lifecycle presets whose lifecycle contains {@code op}.
     */
    public long endOfNextWave(long seq, Op op) {
        if (lifecycle == null) {
            throw new IllegalStateException("No lifecycle for workload " + workload);
        }
        var wave = seq / slots;
        if (seq % slots == 0 && wave > 0 && lifecycle[(int) ((wave - 1) % lifecycle.length)] == op) {
            return seq;
        }
        for (long w = wave; w < wave + lifecycle.length; w++) {
            if (lifecycle[(int) (w % lifecycle.length)] == op) {
                return (w + 1) * slots;
            }
        }
        throw new IllegalArgumentException(op + " is not part of the " + workload + " lifecycle");
    }

    /** TTL (milliseconds) to send with an add; {@code 0} for no TTL. */
    public long ttlMillis(Op op) {
        return switch (op) {
            case ADD_HELD, COUNTER_ADD_HELD -> HELD_TTL_MILLIS;
            case ADD_EXPIRING, COUNTER_ADD_EXPIRING -> expiringTtlMillis;
            default -> 0L;
        };
    }

    /** The value written at {@code seq}: changes every write so each overwrite is a real change. */
    public static String value(int valueSizeBytes, long seq) {
        if (valueSizeBytes <= 0) {
            return "{\"v\":" + seq + "}";
        }
        return "{\"v\":\"" + "x".repeat(valueSizeBytes) + "\",\"n\":" + seq + "}";
    }

    /** The value a {@link Op#COUNTER_ADD} or {@link Op#COUNTER_SET} writes at {@code seq}. */
    public static long counterValue(long seq) {
        return seq;
    }

    /** A JSON merge patch that changes one field, so every patch is a real merge. */
    public static String patch(long seq) {
        return "{\"n\":" + seq + "}";
    }
}
