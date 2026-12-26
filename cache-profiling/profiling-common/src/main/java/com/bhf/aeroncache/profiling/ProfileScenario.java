package com.bhf.aeroncache.profiling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The run parameters every profile shares, read once from {@code -Pprofile.*} system properties: which target
 * and workload preset is driven, whether the gateway's near cache is on, the backend shape, the capture window
 * and the seeded/driven state (cache count, key space, value size, rate, read mix).
 * <p>
 * The workload is validated against {@code operation-profiling/targets.json}, the same table the Operation
 * Profiling workflow uses to plan its matrix, so a preset a target does not implement fails loudly instead of
 * silently profiling something else. {@link #params()} records every dimension in the run's
 * {@link ProfileReport}, so a downstream consumer can key a capture on exactly what produced it.
 *
 * @param target          the profiled target, as named in {@code targets.json} (e.g. {@code http}, {@code cache}).
 * @param workload        the workload preset driven.
 * @param nearCache       whether the gateway near cache is enabled (always {@code false} for the backend cache).
 * @param backend         {@code clustered} or {@code ephemeral}.
 * @param warmupSeconds   warm-up before the capture starts.
 * @param durationSeconds steady-state capture window.
 * @param cacheCount      caches created (and driven) by the load.
 * @param keySpace        distinct keys per cache.
 * @param valueSizeBytes  value payload size ({@code 0} = tiny single-field value).
 * @param ratePerSecond   target aggregate request rate ({@code 0} = unbounded).
 * @param readRatio       fraction of requests that are reads, for presets that mix reads and writes.
 * @param ttlMillis       short TTL for the {@link Workload#TTL} preset's expiring adds.
 * @param seedRatePerSecond rate at which a preset's seed state is written before driving ({@code 0} = unbounded).
 * @param bulkSize        operations per bulk request, for the {@link Workload#BULK} preset.
 */
public record ProfileScenario(String target, Workload workload, boolean nearCache, String backend,
                              long warmupSeconds, long durationSeconds, int cacheCount, int keySpace,
                              int valueSizeBytes, int ratePerSecond, double readRatio, long ttlMillis,
                              int seedRatePerSecond, int bulkSize) {

    private static final String TARGETS_RESOURCE = "/operation-profiling/targets.json";

    /** Read the scenario for {@code target}, defaulting the workload to the target's declared default. */
    public static ProfileScenario read(String target) {
        return read(target, null);
    }

    /**
     * Read the scenario for {@code target}. {@code defaultWorkload} overrides the target's declared default when
     * no {@code profile.workload} is given (the backend cache derives it from the legacy
     * {@code profile.subscriptionMode} knob); {@code null} uses the declared default.
     */
    public static ProfileScenario read(String target, Workload defaultWorkload) {
        var spec = targetSpec(target);
        var supported = supportedWorkloads(spec);
        var fallback = defaultWorkload != null ? defaultWorkload : Workload.parse(spec.path("defaultWorkload").asText());
        var rawWorkload = ProfileProps.str("profile.workload", null);
        var workload = rawWorkload == null ? fallback : Workload.parse(rawWorkload);
        if (!supported.contains(workload)) {
            throw new IllegalArgumentException("Target '" + target + "' does not implement workload " + workload
                    + "; it supports " + supported + " (see " + TARGETS_RESOURCE + ")");
        }

        boolean nearCache;
        if (spec.path("nearCache").asBoolean(false)) {
            nearCache = ProfileProps.boolProp("profile.nearCache", true);
        } else {
            if (ProfileProps.boolProp("profile.nearCache", false)) {
                throw new IllegalArgumentException("Target '" + target + "' has no near cache to enable");
            }
            nearCache = false;
        }

        return new ProfileScenario(
                target,
                workload,
                nearCache,
                ProfileProps.str("profile.backend", "clustered"),
                ProfileProps.longProp("profile.warmupSeconds", 30),
                ProfileProps.longProp("profile.durationSeconds", 120),
                ProfileProps.intProp("profile.cacheCount", 8),
                ProfileProps.intProp("profile.keySpace", 256),
                ProfileProps.intProp("profile.valueSizeBytes", 0),
                ProfileProps.intProp("profile.mutationsPerSecond", 2000),
                ProfileProps.doubleProp("profile.readRatio", 0.5),
                ProfileProps.longProp("profile.ttlMillis", 250),
                ProfileProps.intProp("profile.seedRate", 20_000),
                bulkSize(ProfileProps.intProp("profile.bulkSize", 16)));
    }

    private static int bulkSize(int bulkSize) {
        if (bulkSize < 1) {
            throw new IllegalArgumentException("profile.bulkSize must be at least 1, got " + bulkSize);
        }
        return bulkSize;
    }

    /**
     * Every scenario dimension as {@link ProfileReport} params, merged with the target-specific knobs in
     * {@code extra} (e.g. {@code clientCount}, {@code subscribersPerCache}).
     */
    public Map<String, Object> params(Map<String, Object> extra) {
        var params = new LinkedHashMap<String, Object>();
        params.put("target", target);
        params.put("workload", workload.name());
        params.put("nearCache", nearCache);
        params.put("cacheCount", cacheCount);
        params.put("keySpace", keySpace);
        params.put("valueSizeBytes", valueSizeBytes);
        params.put("mutationsPerSecond", ratePerSecond);
        if (workload.mixesReads()) {
            params.put("readRatio", readRatio);
        }
        if (workload.usesTtl()) {
            params.put("ttlMillis", ttlMillis);
        }
        if (workload == Workload.BULK) {
            params.put("bulkSize", bulkSize);
        }
        if (workload == Workload.STREAM_FANOUT) {
            params.putAll(FanoutSpec.read(this).params());
        }
        params.putAll(extra);
        return params;
    }

    /**
     * Whether every response in this scenario is expected to be SUCCESS, so the run should enforce
     * {@link com.bhf.aeroncache.profiling.load.ResponseTally}. Read-mixing presets are exempt when the near cache
     * is on, because a near-cache read miss legitimately answers UNKNOWN_KEY / 404 (prime-and-return); so are the
     * seeded-state read presets, whose reads a near cache serves the same way.
     * {@link Workload#KV_POINT} is always exempt, keeping the baseline workflows' behaviour unchanged.
     */
    public boolean expectsAllSuccess() {
        if (workload == Workload.STREAM_FANOUT) {
            // Counter fan-out increments seeded counters, so each must succeed; key-value fan-out is unscheduled.
            return FanoutSpec.read(this).counters();
        }
        if (workload == Workload.KV_POINT) {
            return false;
        }
        return !((workload.mixesReads() || workload.readsSeededState()) && nearCache);
    }

    /** The {@code NEAR_CACHE_ENABLED} value to hand the gateway under test. */
    public String nearCacheEnv() {
        return Boolean.toString(nearCache);
    }

    private static JsonNode targetSpec(String target) {
        try (var in = ProfileScenario.class.getResourceAsStream(TARGETS_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(TARGETS_RESOURCE + " missing from the classpath");
            }
            var spec = new ObjectMapper().readTree(in).path("targets").path(target);
            if (spec.isMissingNode()) {
                throw new IllegalArgumentException("Unknown profiling target '" + target + "' in " + TARGETS_RESOURCE);
            }
            return spec;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + TARGETS_RESOURCE, e);
        }
    }

    private static Set<Workload> supportedWorkloads(JsonNode spec) {
        var supported = EnumSet.noneOf(Workload.class);
        spec.path("workloads").forEach(w -> supported.add(Workload.parse(w.asText())));
        return supported;
    }
}
