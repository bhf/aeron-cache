package com.bhf.aeroncache.services.near;

import com.bhf.aeroncache.AeronCache;
import lombok.extern.log4j.Log4j2;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Coordinates near cache re-hydration across a gateway's subscription publishers when the backend cluster
 * connection is lost and restored, and reports when the gateway is "ready" to serve again.
 *
 * <h2>Policy</h2>
 * On disconnect the near cache is stale, so the gateway is marked not-ready and every publisher's near cache
 * state is cleared. On reconnect the caches that were warm before the outage are re-primed, and the gateway
 * stays not-ready until every re-prime's snapshot has fully landed, so no client sees a half-hydrated copy.
 * A timeout is the safety net: if a re-prime never completes, the gateway is marked ready anyway rather than
 * wedged out of rotation.
 *
 * <h2>Threading</h2>
 * {@link #onConnectionChanged(AeronCache, boolean)} and the completion callbacks all run on the single
 * cluster egress thread, so {@link #rememberedWarm} and {@link #outstanding} need no synchronization. Only
 * {@link #generation} (atomic) and the thread-safe {@code readyCallback} cross threads; the timeout task only
 * reads state and flips the ready flag. {@link #generation} is bumped on every connectivity change and tags
 * each reconnect's re-prime completions and timeout, so stale ones from an earlier outage are ignored.
 */
@Log4j2
public final class NearCacheReconnectCoordinator {

    public static final long DEFAULT_REHYDRATE_TIMEOUT_MILLIS = 30_000L;

    private final List<NearCacheReprimer> reprimers;
    private final Consumer<Boolean> readyCallback;
    private final ScheduledExecutorService scheduler;
    private final long rehydrateTimeoutMillis;

    private final AtomicInteger generation = new AtomicInteger();

    private final AtomicInteger readyGeneration = new AtomicInteger(-1);

    private final Map<NearCacheReprimer, Set<String>> rememberedWarm = new IdentityHashMap<>();
    private int outstanding;

    /**
     * @param reprimers              the publishers whose near caches to clear and re-prime (e.g. the cache and
     *                               counters publishers of one gateway).
     * @param readyCallback          invoked with {@code false} on disconnect and {@code true} once re-hydration
     *                               has completed (or timed out); must be thread-safe.
     * @param rehydrateTimeoutMillis how long to wait for all re-primes before marking ready regardless.
     */
    public NearCacheReconnectCoordinator(List<NearCacheReprimer> reprimers, Consumer<Boolean> readyCallback,
                                         long rehydrateTimeoutMillis) {
        this(reprimers, readyCallback, rehydrateTimeoutMillis, Executors.newSingleThreadScheduledExecutor(r -> {
            var t = new Thread(r, "near-cache-rehydrate-timeout");
            t.setDaemon(true);
            return t;
        }));
    }

    NearCacheReconnectCoordinator(List<NearCacheReprimer> reprimers, Consumer<Boolean> readyCallback,
                                  long rehydrateTimeoutMillis, ScheduledExecutorService scheduler) {
        this.reprimers = List.copyOf(reprimers);
        this.readyCallback = readyCallback;
        this.rehydrateTimeoutMillis = rehydrateTimeoutMillis;
        this.scheduler = scheduler;
    }

    /**
     * React to a change in backend cluster connectivity. Invoke on the cluster egress thread.
     *
     * @param cluster   the cluster (used to re-subscribe on reconnect); may be null on the very first connect,
     *                  when there is nothing to re-prime.
     * @param connected whether the backend cluster connection is now up.
     */
    public void onConnectionChanged(AeronCache cluster, boolean connected) {
        final int g = generation.incrementAndGet();

        if (!connected) {
            // Close the gate first, then clear each near cache to a cold slate, remembering what was warm so we
            // can re-prime it on reconnect.
            readyCallback.accept(false);
            rememberedWarm.clear();
            outstanding = 0;
            for (var reprimer : reprimers) {
                if (reprimer.isNearCacheEnabled()) {
                    rememberedWarm.put(reprimer, Set.copyOf(reprimer.warmNearCaches()));
                    reprimer.clearNearCacheState();
                }
            }
            return;
        }

        // Reconnect: re-prime everything that was warm before holding the gate open until it is all hydrated.
        int total = 0;
        for (var warm : rememberedWarm.values()) {
            total += warm.size();
        }
        if (total == 0 || cluster == null) {
            rememberedWarm.clear();
            grantReady(g);
            return;
        }

        outstanding = total;
        log.info("Backend reconnected; re-priming {} near cache(s) before marking ready", total);
        // Set outstanding before starting any re-prime so a (rare) synchronous completion decrements from the
        // correct base. Re-primes normally complete asynchronously on a later egress poll.
        rememberedWarm.forEach((reprimer, warm) ->
                warm.forEach(cacheId -> reprimer.reprimeNearCache(cluster, cacheId, () -> onReprimeComplete(g))));
        rememberedWarm.clear();
        scheduler.schedule(() -> onRehydrateTimeout(g), rehydrateTimeoutMillis, TimeUnit.MILLISECONDS);
    }

    /** One cache finished re-hydrating (or its subscribe terminated). Runs on the egress thread. */
    private void onReprimeComplete(int g) {
        if (g != generation.get()) {
            // A newer disconnect/reconnect superseded this re-prime; ignore its late completion.
            return;
        }
        if (--outstanding <= 0) {
            log.info("Near cache re-hydration complete for generation {}; marking ready", g);
            grantReady(g);
        }
    }

    /** Safety net: re-hydration did not complete in time. Runs on the scheduler thread. */
    private void onRehydrateTimeout(int g) {
        if (g == generation.get() && readyGeneration.get() != g) {
            log.warn("Near cache re-hydration did not complete within {}ms for generation {}; marking ready anyway",
                    rehydrateTimeoutMillis, g);
            grantReady(g);
        }
    }

    private void grantReady(int g) {
        readyGeneration.set(g);
        readyCallback.accept(true);
    }
}
