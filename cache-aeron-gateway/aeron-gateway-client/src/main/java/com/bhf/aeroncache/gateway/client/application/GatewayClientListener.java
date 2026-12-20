package com.bhf.aeroncache.gateway.client.application;

import com.bhf.aeroncache.gateway.client.model.GatewayBulkOpResult;
import com.bhf.aeroncache.gateway.client.model.GatewayStat;
import com.bhf.aeroncache.gateway.client.model.GatewayTimer;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;

import java.util.List;
import java.util.Map;

/**
 * Callback interface for responses, streamed data and updates received by a {@link GatewayClient}.
 * <p>
 * All callbacks are invoked on the {@link GatewayClient}'s agent thread (the thread driving
 * {@link GatewayClient#doWork()}), so implementations must not block.
 * <p>
 * Any {@link java.util.List} or {@link java.util.Map} passed to a callback is owned by the client and
 * reused across frames: it is valid only for the duration of the callback. An implementation that needs
 * to retain the contents beyond the callback must copy them (a shallow copy suffices; the elements are
 * immutable), exactly as accumulating batches for the same {@code correlationId} already requires.
 */
public interface GatewayClientListener {

    /** A response to a request/response command (create/add/get-entry/clear/delete/remove/counter ops). */
    void onCommandResponse(String correlationId, OperationStatus status, String cacheId, String key, String value);

    /**
     * A batch of entries streamed in response to a getEntries command. Accumulate batches with the same
     * {@code correlationId} until {@code endOfBatch}. {@code hash} is the running content hash on earlier
     * batches and the full hash on the final one.
     */
    void onEntries(String correlationId, OperationStatus status, String cacheId, Map<String, String> items, boolean endOfBatch, long hash);

    /**
     * The content hash of a cache, in response to a getCacheHash command. A single frame (mirroring the cluster
     * {@code CacheHashResult}). Default is a no-op for listeners that do not issue hash requests.
     */
    default void onHash(String correlationId, OperationStatus status, String cacheId, long hash) {}

    /** A batch of cache stats streamed in response to a getStats command. */
    void onStats(String correlationId, OperationStatus status, List<GatewayStat> stats, boolean endOfBatch);

    /** A batch of pending TTL removal timers streamed in response to a getTimers command. */
    default void onTimers(String correlationId, OperationStatus status, List<GatewayTimer> timers, boolean endOfBatch) {}

    /** A streaming cache update pushed to a subscribed client. */
    void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value);

    /** An error correlated to a request. */
    void onError(String correlationId, OperationStatus status, String message);

    /**
     * Confirms a subscription is live: the cluster has registered it, so updates will be delivered from now on.
     * Emitted once per subscribe request; callers can use it as a barrier before issuing mutations they expect
     * to be streamed back. Default is a no-op.
     */
    default void onSubscribeAck(String correlationId, OperationStatus status, List<String> cacheIds) {
    }

    /**
     * A batch of bulk operation results in request order, each echoing its operation's {@code requestId}.
     * Accumulate batches with the same {@code correlationId} until {@code endOfBatch}. Default is a no-op.
     */
    default void onBulkResponse(String correlationId, List<GatewayBulkOpResult> results, boolean endOfBatch) {
    }
}
