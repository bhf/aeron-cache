package com.bhf.aeroncache.profiling.stream;

import com.bhf.aeroncache.profiling.FanoutSpec;

import java.util.LinkedHashSet;
import java.util.function.Consumer;

/**
 * Opens cache (fan-out, FULL or counter) subscriptions against a streaming gateway. The per-gateway module supplies
 * the transport (streaming websocket or SSE) and knows its own URL scheme; the harness just asks for the
 * subscriptions it wants. Closing the factory releases the shared transport client.
 */
public interface StreamSubscriberFactory extends AutoCloseable {

    /** Open a whole-cache subscription on the counter cache {@code cacheId}. */
    StreamSubscriber subscribeCounters(String cacheId);

    /**
     * Open a whole-cache FULL subscription on {@code cacheId}, with a snapshot of the cache's current entries when
     * {@code hydrate}. {@code onAnswer} is called once: with {@code SUCCESS} when the gateway acknowledges the
     * subscription, or with a failure status if the connection fails first.
     */
    StreamSubscriber subscribeFull(String cacheId, boolean hydrate, Consumer<String> onAnswer);

    /**
     * Open one {@link FanoutSpec} subscription: on the cache or counter routes per its entity, a single-cache route
     * for one cache and the multi-cache route otherwise, in its mode and narrowed to the group's keys when it has any.
     */
    StreamSubscriber subscribe(FanoutSpec.Group group, FanoutSpec fanout);

    /**
     * The route suffix for {@code group}, relative to the single-cache ({@code .../cache/}, {@code .../counter/}) or
     * multi-cache ({@code .../caches/}, {@code .../counters/}) prefix as {@link #isMulti} says: the comma-joined cache
     * ids, the mode and any keys.
     */
    static String fanoutPath(FanoutSpec.Group group, boolean patch) {
        var path = new StringBuilder(String.join(",", new LinkedHashSet<>(group.cacheIds())))
                .append("?mode=").append(patch ? "patch" : "full");
        if (group.keys() != null) {
            path.append("&keys=").append(String.join(",", new LinkedHashSet<>(group.keys())));
        }
        return path.toString();
    }

    /** Whether {@code group} spans more than one cache, and so needs the multi-cache route. */
    static boolean isMulti(FanoutSpec.Group group) {
        return new LinkedHashSet<>(group.cacheIds()).size() > 1;
    }

    @Override
    void close();
}
