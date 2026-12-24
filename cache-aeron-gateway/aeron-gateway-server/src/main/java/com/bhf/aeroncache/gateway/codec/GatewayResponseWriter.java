package com.bhf.aeroncache.gateway.codec;

import com.bhf.aeroncache.events.CacheUpdateEvent;
import com.bhf.aeroncache.gateway.messages.GatewayBulkResponseEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayCommandResponseEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayEntriesEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayErrorEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayStatsEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayStreamUpdateEncoder;
import com.bhf.aeroncache.gateway.messages.GatewaySubscribeAckEncoder;
import com.bhf.aeroncache.gateway.messages.GatewayTimersEncoder;
import com.bhf.aeroncache.gateway.messages.TimerType;
import com.bhf.aeroncache.gateway.messages.BooleanType;
import com.bhf.aeroncache.gateway.messages.MessageHeaderEncoder;
import com.bhf.aeroncache.gateway.messages.OperationStatus;
import com.bhf.aeroncache.gateway.messages.UpdateEventType;
import com.bhf.aeroncache.gateway.model.BulkOpResultEntry;
import com.bhf.aeroncache.gateway.model.StatEntry;
import com.bhf.aeroncache.gateway.model.TimerEntry;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.RequestId;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.types.ReusableBytes;
import io.aeron.Publication;
import lombok.extern.log4j.Log4j2;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;

import java.util.List;
import java.util.Map;

/**
 * Encodes gateway response/update/error frames (SBE) and publishes them onto a
 * client session's Aeron response {@link Publication}.
 * <p>
 * A single instance is used per response-writing thread (the cluster egress
 * listener thread), so the internal buffer is not shared across threads.
 */
@Log4j2
public class GatewayResponseWriter {

    private static final int MAX_OFFER_ATTEMPTS = 1000;

    private final MutableDirectBuffer buffer = new ExpandableArrayBuffer(4096);
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final GatewayCommandResponseEncoder commandResponseEncoder = new GatewayCommandResponseEncoder();
    private final GatewayStreamUpdateEncoder streamUpdateEncoder = new GatewayStreamUpdateEncoder();
    private final GatewayEntriesEncoder entriesEncoder = new GatewayEntriesEncoder();
    private final com.bhf.aeroncache.gateway.messages.GatewayHashEncoder hashEncoder = new com.bhf.aeroncache.gateway.messages.GatewayHashEncoder();
    private final GatewayStatsEncoder statsEncoder = new GatewayStatsEncoder();
    private final GatewayErrorEncoder errorEncoder = new GatewayErrorEncoder();
    private final GatewaySubscribeAckEncoder subscribeAckEncoder = new GatewaySubscribeAckEncoder();
    private final GatewayBulkResponseEncoder bulkResponseEncoder = new GatewayBulkResponseEncoder();
    private final GatewayTimersEncoder timersEncoder = new GatewayTimersEncoder();

    /**
     * Encode and publish a command response frame.
     */
    public void writeCommandResponse(Publication publication, String correlationId, CacheOperationStatus status,
                                     String cacheId, String key, String value) {
        commandResponseEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .correlationId(nullSafe(correlationId))
                .cacheId(nullSafe(cacheId))
                .key(nullSafe(key))
                .value(nullSafe(value));
        offer(publication, commandResponseEncoder.limit());
    }

    /**
     * Zero-copy command response: the cacheId/key/value result fields are written straight from their backing
     * buffers (for buffer-backed {@link ReusableBytes}) instead of being materialised as Strings first. Fields that
     * are not buffer-backed (e.g. a counter's long value) fall back to their text form.
     */
    public void writeCommandResponse(Publication publication, RequestId correlationId, CacheOperationStatus status,
                                     Reusable cacheId, Reusable key, Reusable value) {
        var enc = commandResponseEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status));
        if (correlationId != null && correlationId.isByteBacked()) {
            enc.putCorrelationId(correlationId.buffer(), correlationId.byteOffset(), correlationId.length());
        } else {
            enc.correlationId(correlationId == null ? "" : correlationId.getRequestId());
        }
        if (cacheId instanceof ReusableBytes b) {
            enc.putCacheId(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.cacheId(textOf(cacheId));
        }
        if (key instanceof ReusableBytes b) {
            enc.putKey(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.key(textOf(key));
        }
        if (value instanceof ReusableBytes b) {
            enc.putValue(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.value(textOf(value));
        }
        offer(publication, commandResponseEncoder.limit());
    }

    /**
     * Command response for a counter op: cacheId/key go zero-copy from their buffers, the correlationId from the
     * result's byte-backed requestId, and only the counter's numeric value is rendered as text (unavoidable).
     */
    public void writeCommandResponse(Publication publication, RequestId correlationId, CacheOperationStatus status,
                                     Reusable cacheId, Reusable key, String value) {
        var enc = commandResponseEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status));
        if (correlationId != null && correlationId.isByteBacked()) {
            enc.putCorrelationId(correlationId.buffer(), correlationId.byteOffset(), correlationId.length());
        } else {
            enc.correlationId(correlationId == null ? "" : correlationId.getRequestId());
        }
        if (cacheId instanceof ReusableBytes b) {
            enc.putCacheId(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.cacheId(textOf(cacheId));
        }
        if (key instanceof ReusableBytes b) {
            enc.putKey(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.key(textOf(key));
        }
        enc.value(nullSafe(value));
        offer(publication, commandResponseEncoder.limit());
    }

    /**
     * Fully zero-copy command response for a near-cache point read: the correlationId, cacheId and key are written
     * straight from their byte-views over the inbound request frame, and a buffer-backed value straight from its
     * bytes. A non buffer-backed value (a counter long, or {@code null}) falls back to its text form. The three views
     * and the value must stay valid for the duration of the call - they are owned by the single agent thread serving
     * the read, which encodes and offers the frame before the inbound buffer is reused.
     */
    public void writeCommandResponse(Publication publication, DirectBuffer correlationIdView, CacheOperationStatus status,
                                     DirectBuffer cacheIdView, DirectBuffer keyView, Object value) {
        var enc = commandResponseEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status));
        enc.putCorrelationId(correlationIdView, 0, correlationIdView.capacity());
        enc.putCacheId(cacheIdView, 0, cacheIdView.capacity());
        enc.putKey(keyView, 0, keyView.capacity());
        if (value instanceof ReusableBytes b) {
            enc.putValue(b.buffer(), b.byteOffset(), b.length());
        } else {
            enc.value(value == null ? "" : String.valueOf(value));
        }
        offer(publication, commandResponseEncoder.limit());
    }

    /** The text form of a reusable field for a String setter fallback: "" for null, else its {@code value()} as text. */
    private static String textOf(Reusable field) {
        return field == null ? "" : String.valueOf(field.value());
    }

    /**
     * Encode and publish a batch of streamed cache/counter entries in response to a getEntries command.
     * <p>
     * Mirrors the cluster {@code AllCacheEntriesResult}: entries are delivered in one or more batches,
     * and the final batch for a request carries {@code endOfBatch=true}.
     *
     * @param items      the key/value pairs in this batch (may be empty for a terminal end-of-batch frame).
     * @param endOfBatch {@code true} when this is the final batch for the request.
     * @param hash       the content hash: the running hash on earlier batches, the full hash on the final batch.
     */
    public void writeEntries(Publication publication, String correlationId, CacheOperationStatus status,
                             String cacheId, Map<String, String> items, boolean endOfBatch, long hash) {
        var entriesEnc = entriesEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .endOfBatch(mapBoolean(endOfBatch))
                .hash(hash);
        var itemsEnc = entriesEnc.itemsCount(items.size());
        for (Map.Entry<String, String> entry : items.entrySet()) {
            itemsEnc.next()
                    .key(nullSafe(entry.getKey()))
                    .value(nullSafe(entry.getValue()));
        }
        entriesEnc.correlationId(nullSafe(correlationId))
                .cacheId(nullSafe(cacheId));
        offer(publication, entriesEncoder.limit());
    }

    /**
     * Zero-copy entries batch: each item's key/value and the cacheId are written straight from their backing
     * buffers (buffer-backed {@link ReusableBytes}) instead of through an intermediate {@code Map<String,String>}.
     * Non-buffer-backed values (e.g. counter longs) fall back to their text form.
     */
    public void writeEntries(Publication publication, RequestId correlationId, CacheOperationStatus status,
                             Reusable cacheId, java.util.Map<? extends Reusable, ? extends Reusable> items,
                             boolean endOfBatch, long hash) {
        var entriesEnc = entriesEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .endOfBatch(mapBoolean(endOfBatch))
                .hash(hash);
        var itemsEnc = entriesEnc.itemsCount(items.size());
        for (var entry : items.entrySet()) {
            itemsEnc.next();
            Reusable itemKey = entry.getKey();
            Reusable itemValue = entry.getValue();
            if (itemKey instanceof ReusableBytes b) {
                itemsEnc.putKey(b.buffer(), b.byteOffset(), b.length());
            } else {
                itemsEnc.key(textOf(itemKey));
            }
            if (itemValue instanceof ReusableBytes b) {
                itemsEnc.putValue(b.buffer(), b.byteOffset(), b.length());
            } else {
                itemsEnc.value(textOf(itemValue));
            }
        }
        if (correlationId != null && correlationId.isByteBacked()) {
            entriesEncoder.putCorrelationId(correlationId.buffer(), correlationId.byteOffset(), correlationId.length());
        } else {
            entriesEncoder.correlationId(correlationId == null ? "" : correlationId.getRequestId());
        }
        if (cacheId instanceof ReusableBytes b) {
            entriesEncoder.putCacheId(b.buffer(), b.byteOffset(), b.length());
        } else {
            entriesEncoder.cacheId(textOf(cacheId));
        }
        offer(publication, entriesEncoder.limit());
    }

    /**
     * Encode and publish a cache content-hash frame in response to a getHash command.
     * <p>
     * Mirrors the cluster {@code CacheHashResult}: a single frame carrying the cache's content hash.
     *
     * @param hash the content hash, computed in canonical (sorted-key) order.
     */
    public void writeHash(Publication publication, String correlationId, CacheOperationStatus status,
                          String cacheId, long hash) {
        hashEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .hash(hash)
                .correlationId(nullSafe(correlationId))
                .cacheId(nullSafe(cacheId));
        offer(publication, hashEncoder.limit());
    }

    /** Zero-copy hash response: the cacheId is written straight from its backing buffer. */
    public void writeHash(Publication publication, RequestId correlationId, CacheOperationStatus status,
                          Reusable cacheId, long hash) {
        hashEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .hash(hash);
        if (correlationId != null && correlationId.isByteBacked()) {
            hashEncoder.putCorrelationId(correlationId.buffer(), correlationId.byteOffset(), correlationId.length());
        } else {
            hashEncoder.correlationId(correlationId == null ? "" : correlationId.getRequestId());
        }
        if (cacheId instanceof ReusableBytes b) {
            hashEncoder.putCacheId(b.buffer(), b.byteOffset(), b.length());
        } else {
            hashEncoder.cacheId(textOf(cacheId));
        }
        offer(publication, hashEncoder.limit());
    }

    /**
     * Encode and publish a batch of cache stats in response to a getStats command.
     * <p>
     * Mirrors the cluster {@code AllCacheStatsResult}: stats are delivered as a group,
     * and the final batch for a request carries {@code endOfBatch=true}.
     *
     * @param stats      the stats records in this batch.
     * @param endOfBatch {@code true} when this is the final batch for the request.
     */
    public void writeStats(Publication publication, String correlationId, CacheOperationStatus status,
                           List<StatEntry> stats, boolean endOfBatch) {
        var statsEnc = statsEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .endOfBatch(mapBoolean(endOfBatch));
        var groupEnc = statsEnc.statsCount(stats.size());
        for (StatEntry stat : stats) {
            groupEnc.next()
                    .addedCount(stat.addedCount())
                    .removedCount(stat.removedCount())
                    .clearedCount(stat.clearedCount())
                    .size(stat.size())
                    .cacheId(nullSafe(stat.cacheId()));
        }
        statsEnc.correlationId(nullSafe(correlationId));
        offer(publication, statsEncoder.limit());
    }

    /**
     * Encode and publish a batch of pending TTL removal timers in response to a getTimers command.
     * <p>
     * Mirrors the cluster {@code AllTimersResult}: timers are delivered as a group, and the final
     * batch for a request carries {@code endOfBatch=true}.
     *
     * @param timers     the timer records in this batch.
     * @param endOfBatch {@code true} when this is the final batch for the request.
     */
    public void writeTimers(Publication publication, String correlationId, CacheOperationStatus status,
                            List<TimerEntry> timers, boolean endOfBatch) {
        var timersEnc = timersEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .endOfBatch(mapBoolean(endOfBatch));
        var groupEnc = timersEnc.timersCount(timers.size());
        for (TimerEntry timer : timers) {
            groupEnc.next()
                    .timerType(mapTimerType(timer.timerType()))
                    .deadline(timer.deadline())
                    .cacheId(nullSafe(timer.cacheId()))
                    .key(nullSafe(timer.key()));
        }
        timersEnc.correlationId(nullSafe(correlationId));
        offer(publication, timersEncoder.limit());
    }

    private static TimerType mapTimerType(String timerType) {
        return "COUNTER".equals(timerType) ? TimerType.COUNTER : TimerType.CACHE;
    }

    /**
     * Encode and publish a streaming update frame from raw fields, so callers can drive it from a reused
     * flyweight without allocating a {@link CacheUpdateEvent} per update.
     * <p>
     * On the fan-out path the key and the requestId arrive byte-backed from the cluster egress result, so both are
     * written straight from their buffers (zero copy) when they are; a non-byte-backed key or requestId (e.g. a
     * cache-level clear/delete carrying only a String requestId) falls back to its text form.
     */
    public void writeStreamUpdate(Publication publication, CacheUpdateEvent.EventType eventType,
                                  Reusable<?> cacheId, Reusable<?> key, Object itemValue, RequestId requestId) {
        streamUpdateEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .eventType(mapEventType(eventType));
        if (cacheId instanceof ReusableBytes bytes) {
            streamUpdateEncoder.putCacheId(bytes.buffer(), bytes.byteOffset(), bytes.length());
        } else {
            streamUpdateEncoder.cacheId(textOf(cacheId));
        }
        if (key instanceof ReusableBytes bytes) {
            streamUpdateEncoder.putKey(bytes.buffer(), bytes.byteOffset(), bytes.length());
        } else {
            streamUpdateEncoder.key(textOf(key));
        }
        // A buffer-backed value (the common regular-cache case) is written straight from its bytes; a non-text
        // value such as a counter long, or a null, falls back to its String form.
        if (itemValue instanceof ReusableBytes bytes) {
            streamUpdateEncoder.putValue(bytes.buffer(), bytes.byteOffset(), bytes.length());
        } else {
            streamUpdateEncoder.value(nullSafe(itemValue == null ? null : String.valueOf(itemValue)));
        }
        if (requestId != null && requestId.isByteBacked()) {
            streamUpdateEncoder.putCorrelationId(requestId.buffer(), requestId.byteOffset(), requestId.length());
        } else {
            streamUpdateEncoder.correlationId(requestId == null ? "" : requestId.getRequestId());
        }
        offer(publication, streamUpdateEncoder.limit());
    }

    /**
     * Encode and publish a subscription-confirmed ack frame.
     * <p>
     * Emitted once per subscribe request when the cluster has registered the subscription, so the client
     * knows updates for the requested caches will now be delivered.
     *
     * @param correlationId the correlation id echoed from the subscribe request.
     * @param cacheIds      the caches the subscription now covers.
     */
    public void writeSubscribeAck(Publication publication, String correlationId, CacheOperationStatus status,
                                  List<String> cacheIds) {
        var ackEnc = subscribeAckEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status));
        var idsEnc = ackEnc.cacheIdsCount(cacheIds.size());
        for (String cacheId : cacheIds) {
            idsEnc.next().cacheId(nullSafe(cacheId));
        }
        ackEnc.correlationId(nullSafe(correlationId));
        offer(publication, subscribeAckEncoder.limit());
    }

    /**
     * Encode and publish a batch of bulk operation results.
     * <p>
     * Mirrors the cluster {@code BulkCacheOpsResult}: results are delivered in one or more batches (each
     * result in request order, echoing its operation's own {@code requestId}), and the final batch for a
     * request carries {@code endOfBatch=true}.
     *
     * @param correlationId the correlation id echoed from the bulk request.
     * @param operations    the per-operation results in this batch, in request order.
     * @param endOfBatch    {@code true} when this is the final batch for the request.
     */
    public void writeBulkResponse(Publication publication, String correlationId, List<BulkOpResultEntry> operations,
                                  boolean endOfBatch) {
        var bulkEnc = bulkResponseEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .endOfBatch(mapBoolean(endOfBatch));
        var groupEnc = bulkEnc.operationsCount(operations.size());
        for (BulkOpResultEntry op : operations) {
            groupEnc.next()
                    .status(mapStatus(op.status()))
                    .requestId(nullSafe(op.requestId()))
                    .cacheId(nullSafe(op.cacheId()))
                    .key(nullSafe(op.key()))
                    .value(nullSafe(op.value()));
        }
        bulkEnc.correlationId(nullSafe(correlationId));
        offer(publication, bulkResponseEncoder.limit());
    }

    /**
     * Encode and publish an error frame.
     */
    public void writeError(Publication publication, String correlationId, CacheOperationStatus status, String message) {
        errorEncoder.wrapAndApplyHeader(buffer, 0, headerEncoder)
                .status(mapStatus(status))
                .correlationId(nullSafe(correlationId))
                .message(nullSafe(message));
        offer(publication, errorEncoder.limit());
    }

    private void offer(Publication publication, int length) {
        if (publication == null || !publication.isConnected()) {
            log.debug("Response publication not connected, dropping frame of length {}", length);
            return;
        }
        for (int attempt = 0; attempt < MAX_OFFER_ATTEMPTS; attempt++) {
            long result = publication.offer(buffer, 0, length);
            if (result > 0) {
                return;
            }
            if (result == Publication.CLOSED || result == Publication.NOT_CONNECTED || result == Publication.MAX_POSITION_EXCEEDED) {
                log.debug("Dropping frame, publication result {}", result);
                return;
            }
        }
        log.warn("Gave up offering frame of length {} after {} attempts", length, MAX_OFFER_ATTEMPTS);
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static BooleanType mapBoolean(boolean value) {
        return value ? BooleanType.T : BooleanType.F;
    }

    private static OperationStatus mapStatus(CacheOperationStatus status) {
        if (status == null) {
            return OperationStatus.NONE;
        }
        try {
            return OperationStatus.valueOf(status.name());
        } catch (IllegalArgumentException e) {
            return OperationStatus.ERROR;
        }
    }

    private static UpdateEventType mapEventType(CacheUpdateEvent.EventType eventType) {
        return switch (eventType) {
            case ADD_ITEM -> UpdateEventType.ADD_ITEM;
            case PATCH_ITEM -> UpdateEventType.PATCH_ITEM;
            case REMOVE_ITEM -> UpdateEventType.REMOVE_ITEM;
            case CLEAR_CACHE -> UpdateEventType.CLEAR_CACHE;
            case DELETE_CACHE -> UpdateEventType.DELETE_CACHE;
        };
    }
}
