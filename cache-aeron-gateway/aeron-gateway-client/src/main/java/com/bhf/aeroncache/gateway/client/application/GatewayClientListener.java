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

    /**
     * A response to a request/response command (create/add/get-entry/clear/delete/remove/counter ops).
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the operation status.
     * @param cacheId       the cache the command targeted.
     * @param key           the entry key, if applicable (may be empty).
     * @param value         the entry value, if applicable (may be empty).
     */
    void onCommandResponse(String correlationId, OperationStatus status, String cacheId, String key, String value);

    /**
     * A batch of entries streamed in response to a getEntries command.
     * <p>
     * Entries are delivered in one or more batches; the final batch carries {@code endOfBatch=true}.
     * Accumulate across invocations with the same {@code correlationId} until an end-of-batch frame.
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the operation status.
     * @param cacheId       the cache the entries belong to.
     * @param items         the key/value pairs in this batch (may be empty on a terminal frame).
     * @param endOfBatch    {@code true} when this is the final batch for the request.
     * @param hash          the content hash: the running hash on earlier batches, the full hash on the final batch.
     */
    void onEntries(String correlationId, OperationStatus status, String cacheId, Map<String, String> items, boolean endOfBatch, long hash);

    /**
     * The content hash of a cache, in response to a getCacheHash command. A single frame (mirroring the
     * cluster {@code CacheHashResult}). Default is a no-op for listeners that do not issue hash requests.
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the operation status.
     * @param cacheId       the cache the hash belongs to.
     * @param hash          the content hash, computed in canonical (sorted-key) order.
     */
    default void onHash(String correlationId, OperationStatus status, String cacheId, long hash) {}

    /**
     * A batch of cache stats streamed in response to a getStats command.
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the operation status.
     * @param stats         the stats records in this batch.
     * @param endOfBatch    {@code true} when this is the final batch for the request.
     */
    void onStats(String correlationId, OperationStatus status, List<GatewayStat> stats, boolean endOfBatch);

    /**
     * A batch of pending TTL removal timers streamed in response to a getTimers command.
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the operation status.
     * @param timers        the timer records in this batch, each tagged with its type.
     * @param endOfBatch    {@code true} when this is the final batch for the request.
     */
    default void onTimers(String correlationId, OperationStatus status, List<GatewayTimer> timers, boolean endOfBatch) {}

    /**
     * A streaming cache update pushed to a subscribed client.
     *
     * @param correlationId the subscription's correlation id.
     * @param eventType     the type of update.
     * @param cacheId       the cache the update belongs to.
     * @param key           the entry key, if applicable (may be empty).
     * @param value         the entry value, if applicable (may be empty).
     */
    void onStreamUpdate(String correlationId, UpdateEventType eventType, String cacheId, String key, String value);

    /**
     * An error correlated to a request.
     *
     * @param correlationId the correlation id echoed from the originating command.
     * @param status        the error status.
     * @param message       a human readable error message.
     */
    void onError(String correlationId, OperationStatus status, String message);

    /**
     * Confirms a subscription is now live: the cluster has registered it, so updates for the requested
     * caches will be delivered from this point on. Emitted once per subscribe request.
     * <p>
     * Callers can use this as a barrier before issuing mutations they expect to be streamed back, instead
     * of guessing with a fixed delay. Default is a no-op for listeners that do not need it.
     *
     * @param correlationId the correlation id echoed from the subscribe request.
     * @param status        the subscription status.
     * @param cacheIds      the caches the subscription now covers.
     */
    default void onSubscribeAck(String correlationId, OperationStatus status, List<String> cacheIds) {
    }

    /**
     * A batch of bulk operation results, correlated via {@code correlationId}.
     * <p>
     * Results are delivered in one or more batches; the final batch carries {@code endOfBatch=true}. Each
     * batch carries its {@link GatewayBulkOpResult}s in request order (each also echoes its operation's own
     * {@code requestId}). Clients accumulate across batches for the same {@code correlationId} until an
     * end-of-batch frame. Default is a no-op for listeners that do not issue bulk requests.
     *
     * @param correlationId the correlation id echoed from the bulk request.
     * @param results       the per-operation results in this batch, in request order.
     * @param endOfBatch    {@code true} when this is the final batch for the request.
     */
    default void onBulkResponse(String correlationId, List<GatewayBulkOpResult> results, boolean endOfBatch) {
    }
}
