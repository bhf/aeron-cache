package com.bhf.aeroncache.profiling.load;

import com.bhf.aeroncache.gateway.client.application.GatewayClient;

/**
 * Maps a {@link KeyOpSchedule.Op} onto the binary Aeron {@link GatewayClient}, shared by the drivers that speak
 * SBE to an Aeron gateway (the backend-cache profile's in-orchestrator gateway, and the aeron gateway profile).
 */
public final class GatewayClientOps {

    private GatewayClientOps() {
    }

    /**
     * Offer the operation at {@code seq} on {@code client}.
     *
     * @return the client's offer result: negative when the publication refused it (back-pressure etc.).
     */
    public static long issue(GatewayClient client, KeyOpSchedule schedule, long seq, String correlationId,
                             String cacheId, int valueSizeBytes) {
        var op = schedule.op(seq);
        var key = schedule.key(seq);
        return switch (op) {
            case GET -> client.getEntry(correlationId, cacheId, key);
            case ADD, ADD_HELD, ADD_EXPIRING -> client.addEntry(correlationId, cacheId, key,
                    KeyOpSchedule.value(valueSizeBytes, seq), schedule.ttlMillis(op));
            case PATCH -> client.patchEntry(correlationId, cacheId, key, KeyOpSchedule.patch(seq));
            case REMOVE -> client.removeEntry(correlationId, cacheId, key);
            case CANCEL_REMOVAL -> client.cancelItemRemoval(correlationId, cacheId, key);
            case COUNTER_ADD, COUNTER_ADD_HELD, COUNTER_ADD_EXPIRING -> client.addCounterEntry(correlationId, cacheId,
                    key, KeyOpSchedule.counterValue(seq), schedule.ttlMillis(op));
            case COUNTER_GET -> client.getCounterEntry(correlationId, cacheId, key);
            case COUNTER_CANCEL_REMOVAL -> client.cancelCounterItemRemoval(correlationId, cacheId, key);
            case GET_ALL -> client.getEntries(correlationId, cacheId);
            case COUNTER_GET_ALL -> client.getCounterEntries(correlationId, cacheId);
            case GET_HASH -> client.getCacheHash(correlationId, cacheId);
            case COUNTER_GET_HASH -> client.getCounterCacheHash(correlationId, cacheId);
            // The binary gateway lists caches through the stats commands (see docs/gateway-feature-matrix.md).
            case STATS, LIST_CACHES -> client.getStats(correlationId);
            case COUNTER_STATS, LIST_COUNTER_CACHES -> client.getCounterStats(correlationId);
            case TIMERS -> client.getTimers(correlationId);
            case INCREMENT -> client.incrementCounter(correlationId, cacheId, key, KeyOpSchedule.COUNTER_DELTA, 0L);
            case DECREMENT -> client.decrementCounter(correlationId, cacheId, key, KeyOpSchedule.COUNTER_DELTA, 0L);
            case COUNTER_SET -> client.setCounter(correlationId, cacheId, key, KeyOpSchedule.counterValue(seq), 0L);
            case COUNTER_REMOVE -> client.removeCounterEntry(correlationId, cacheId, key);
        };
    }
}
