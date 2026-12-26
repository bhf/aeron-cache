package com.bhf.aeroncache.profiling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * How {@link Workload#STREAM_FANOUT} subscribers subscribe, read once from {@code -Pprofile.*} and shared by every
 * fan-out target so each one opens the same shape of subscription on its own transport.
 * <ul>
 *   <li>{@code profile.fanoutEntity}: {@code CACHES} (default) fans out key-value writes; {@code COUNTERS} subscribes
 *       to counter caches and fans out counter increments (driven by the {@link
 *       com.bhf.aeroncache.profiling.load.KeyOpSchedule} counter fan-out schedule).</li>
 *   <li>{@code profile.subscriptionMode}: {@code PATCH} (default) or {@code FULL} updates. Counter subscriptions
 *       are always FULL (the gateways reject PATCH for counters), whatever this says.</li>
 *   <li>{@code profile.fanoutSelector}: {@link Selector#CACHE} (default) subscribes each subscriber to one whole
 *       cache; {@link Selector#KEYS} to only the first {@code profile.fanoutKeys} keys of each cache (writes still
 *       hit every key, so the gateway's key filtering is on the hot path); {@link Selector#MULTI} to every cache in
 *       one subscription.</li>
 * </ul>
 * The defaults reproduce the historical fan-out (one whole-cache PATCH subscription per cache), so the fixed baseline
 * workflows are unchanged.
 *
 * @param counters whether the fan-out is of counter caches (rather than key-value caches).
 * @param patch    whether subscriptions are in PATCH (rather than FULL) mode.
 * @param selector what each subscription covers.
 * @param keys     the keys a {@link Selector#KEYS} subscription covers in each cache; empty otherwise.
 */
public record FanoutSpec(boolean counters, boolean patch, Selector selector, List<String> keys) {

    /** What one fan-out subscription covers. */
    public enum Selector {
        /** One whole cache. */
        CACHE,
        /** The first {@code profile.fanoutKeys} keys of one cache. */
        KEYS,
        /** Every cache, as one multi-cache subscription. */
        MULTI
    }

    /** Read the fan-out shape for a scenario (its key space bounds a key-level selector). */
    public static FanoutSpec read(ProfileScenario scenario) {
        var rawEntity = ProfileProps.str("profile.fanoutEntity", "CACHES").trim().toUpperCase(Locale.ROOT);
        final boolean counters = switch (rawEntity) {
            case "CACHES" -> false;
            case "COUNTERS" -> true;
            default -> throw new IllegalArgumentException("Unknown profile.fanoutEntity '" + rawEntity
                    + "'; expected CACHES or COUNTERS");
        };
        var patch = !counters && !"FULL".equalsIgnoreCase(ProfileProps.str("profile.subscriptionMode", "PATCH"));
        var rawSelector = ProfileProps.str("profile.fanoutSelector", "CACHE").trim().toUpperCase(Locale.ROOT);
        final Selector selector;
        try {
            selector = Selector.valueOf(rawSelector);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown profile.fanoutSelector '" + rawSelector
                    + "'; expected CACHE, KEYS or MULTI", e);
        }
        var keys = new ArrayList<String>();
        if (selector == Selector.KEYS) {
            var count = Math.min(scenario.keySpace(), ProfileProps.intProp("profile.fanoutKeys", 16));
            if (count < 1) {
                throw new IllegalArgumentException("profile.fanoutKeys must be at least 1");
            }
            for (int i = 0; i < count; i++) {
                keys.add("k" + i);
            }
        }
        return new FanoutSpec(counters, patch, selector, List.copyOf(keys));
    }

    /**
     * One subscription request: the caches it covers and, parallel to them, the key each entry targets
     * ({@code keys == null} for whole-cache subscriptions).
     */
    public record Group(List<String> cacheIds, List<String> keys) {
    }

    /** The subscriptions one subscriber opens over {@code cacheIds}, per the selector. */
    public List<Group> groups(List<String> cacheIds) {
        return switch (selector) {
            case CACHE -> cacheIds.stream().map(id -> new Group(List.of(id), null)).toList();
            case KEYS -> cacheIds.stream().map(id -> new Group(keys.stream().map(k -> id).toList(), keys)).toList();
            case MULTI -> List.of(new Group(List.copyOf(cacheIds), null));
        };
    }

    /** The mode name the gateways' APIs use: {@code PATCH} or {@code FULL}. */
    public String modeName() {
        return patch ? "PATCH" : "FULL";
    }

    /** The fan-out dimensions for a {@link ProfileReport}. */
    public Map<String, Object> params() {
        var params = new LinkedHashMap<String, Object>();
        params.put("fanoutEntity", counters ? "COUNTERS" : "CACHES");
        params.put("subscriptionMode", modeName());
        params.put("fanoutSelector", selector.name());
        if (selector == Selector.KEYS) {
            params.put("fanoutKeys", keys.size());
        }
        return params;
    }
}
