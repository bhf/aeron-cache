package com.bhf.aeroncache.sse.application;

import io.jooby.Context;
import io.jooby.ServerSentEmitter;
import io.jooby.ServerSentMessage;
import io.jooby.output.Output;
import lombok.extern.log4j.Log4j2;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodically sends an SSE comment to every active emitter. Jooby only notices that an SSE client has gone when
 * it next writes to it, so without this a client that leaves while its caches are quiet is never cleaned up.
 *
 * <p>This is used instead of {@link ServerSentEmitter#keepAlive(long)} because Jooby sends that heartbeat as a
 * {@code data:} event, which clients would receive as a (non-JSON) update. Clients ignore comments.
 */
@Log4j2
final class SSEKeepAlive {

    static final long INTERVAL_SECONDS = 15;

    private static final byte[] COMMENT = ":keepalive\n\n".getBytes(StandardCharsets.UTF_8);

    private final Collection<ServerSentEmitter> emitters;

    /**
     * @param emitters a live, concurrently iterable view of the active emitters.
     */
    SSEKeepAlive(Collection<ServerSentEmitter> emitters) {
        this.emitters = emitters;
    }

    /** Start sending keep-alives on a daemon thread. */
    void start() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("sse-keep-alive").factory());
        scheduler.scheduleWithFixedDelay(this::sendAll, INTERVAL_SECONDS, INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    /** Send one keep-alive to every emitter; an emitter whose client has gone runs its close task. */
    void sendAll() {
        for (var emitter : emitters) {
            try {
                emitter.send(new KeepAliveComment());
            } catch (Exception e) {
                log.warn("Failed to send keep-alive on SSE sessionId {}", emitter.getId(), e);
            }
        }
    }

    /** A message that encodes to an SSE comment rather than an event. */
    static final class KeepAliveComment extends ServerSentMessage {

        KeepAliveComment() {
            super("");
        }

        @Override
        public Output encode(Context ctx) {
            return ctx.getOutputFactory().wrap(COMMENT);
        }
    }
}
