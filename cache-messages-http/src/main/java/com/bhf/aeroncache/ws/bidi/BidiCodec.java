package com.bhf.aeroncache.ws.bidi;

import com.bhf.aeroncache.events.StreamingUpdate;
import com.bhf.aeroncache.models.bulk.responses.CacheOperationResponse;
import com.bhf.aeroncache.models.results.AllTimersResult;
import com.bhf.aeroncache.models.results.BulkCacheOpsResult;
import com.bhf.aeroncache.models.results.CacheOperationResultDetails;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheStats;
import com.bhf.aeroncache.models.results.CacheStatsResult;
import com.bhf.aeroncache.models.results.TimerDetails;
import com.bhf.aeroncache.ws.bidi.messages.BidiBulkResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiClientMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiCommandResponse;
import com.bhf.aeroncache.ws.bidi.messages.BidiEntries;
import com.bhf.aeroncache.ws.bidi.messages.BidiServerMessage;
import com.bhf.aeroncache.ws.bidi.messages.BidiStats;
import com.bhf.aeroncache.ws.bidi.messages.BidiStreamUpdate;
import com.bhf.aeroncache.ws.bidi.messages.BidiTimers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.bhf.aeroncache.encoding.JsonText.textOf;

/**
 * The (de)serialization seam for the bidirectional websocket protocol, so the gateway's JSON implementation can
 * be swapped without touching the route handler.
 *
 * <p>Two implementations exist, selected by the {@code BIDI_JSON_IMPL} gateway environment variable (default
 * {@code jackson}): the hand-rolled streaming-Jackson path the gateway has always used, and a dsl-json path
 * built for an allocation A/B. Both are byte-for-byte identical on the wire (pinned by the codec parity tests),
 * so the only thing that varies between runs is the allocation profile - the point of the comparison.</p>
 */
public interface BidiCodec {

    /** Decode an inbound client frame from its raw UTF-8 bytes. */
    BidiClientMessage parse(byte[] json);

    /** Decode an inbound client frame from its text form (fallback when the transport does not expose bytes). */
    BidiClientMessage parse(String json);

    /** Encode an outbound server frame to the UTF-8 JSON bytes to send on the websocket. */
    byte[] encode(BidiServerMessage message);

    // The rest encode a frame from decoded fields, which may only be valid until the call returns. A cacheId, key or
    // value is a String or a Reusable. By default they build the frame from Strings, for an implementation that can't
    // write the fields as they are.

    default byte[] encodeCommandResponse(String correlationId, CacheOperationStatus status, Object cacheId, Object key,
                                         Object value) {
        return encode(BidiCommandResponse.of(correlationId, status, textOf(cacheId), textOf(key), textOf(value)));
    }

    default byte[] encodeStreamUpdate(StreamingUpdate update) {
        return encode(BidiStreamUpdate.from(update));
    }

    /**
     * @param entries passes each entry's key and value to the visitor it is given.
     */
    default byte[] encodeEntries(String correlationId, CacheOperationStatus status, Object cacheId,
                                 Consumer<BiConsumer<Object, Object>> entries, boolean endOfBatch, long hash) {
        final Map<String, String> items = new LinkedHashMap<>();
        entries.accept((key, value) -> items.put(textOf(key), textOf(value)));
        return encode(BidiEntries.of(correlationId, status, textOf(cacheId), items, endOfBatch, hash));
    }

    default byte[] encodeStats(String correlationId, CacheStatsResult<?> result) {
        final List<BidiStats.StatEntry> stats = new ArrayList<>(result.getStats().size());
        for (CacheStats<?> stat : result.getStats()) {
            stats.add(new BidiStats.StatEntry(textOf(stat.getCacheId()), stat.addedCount, stat.removedCount,
                    stat.clearedCount, stat.size));
        }
        return encode(BidiStats.of(correlationId, result.getOperationStatus(), stats, true));
    }

    default byte[] encodeTimers(String correlationId, AllTimersResult<?, ?> result) {
        final List<BidiTimers.TimerEntry> timers = new ArrayList<>(result.getTimers().size());
        for (TimerDetails<?, ?> timer : result.getTimers()) {
            timers.add(new BidiTimers.TimerEntry(timer.timerType.name(), textOf(timer.getCacheId()),
                    textOf(timer.getKey()), timer.deadline));
        }
        return encode(BidiTimers.of(correlationId, result.getOperationStatus(), timers, result.isEndOfBatch()));
    }

    default byte[] encodeBulkResponse(String correlationId, BulkCacheOpsResult<?, ?, ?> result) {
        final List<CacheOperationResponse> responses = new ArrayList<>();
        for (CacheOperationResultDetails<?, ?, ?> details : result.getOperations()) {
            responses.add(new CacheOperationResponse(details.getRequestId(), details.getOperationStatus(),
                    textOf(details.getCacheId()), textOf(details.getKey()), textOf(details.getValue())));
        }
        return encode(BidiBulkResponse.of(correlationId, responses, result.isEndOfBatch()));
    }
}
