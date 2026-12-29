package com.bhf.aeroncache.ws.handlers;

import io.jooby.WebSocket;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The websocket behind one subscription. Once it has closed nothing more is worth encoding or sending, but the
 * subscription must still be dropped: it may have been registered after the close was handled.
 */
final class SubscriberSocket {

    private final WebSocket ws;
    private final Runnable dropSubscription;
    private final AtomicBoolean dropped = new AtomicBoolean();

    SubscriberSocket(WebSocket ws, Runnable dropSubscription) {
        this.ws = ws;
        this.dropSubscription = dropSubscription;
    }

    /** Whether to send. The first call to find the websocket closed drops the subscription. */
    boolean isOpen() {
        if (ws.isOpen()) {
            return true;
        }
        if (dropped.compareAndSet(false, true)) {
            dropSubscription.run();
        }
        return false;
    }
}
