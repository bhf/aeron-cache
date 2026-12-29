package com.bhf.aeroncache.ws.handlers;

import io.jooby.WebSocket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubscriberSocketTest {

    private final AtomicBoolean open = new AtomicBoolean(true);
    private final AtomicInteger drops = new AtomicInteger();
    private final SubscriberSocket sut = new SubscriberSocket(websocket(), drops::incrementAndGet);

    @Test
    @DisplayName("Should keep the subscription while the websocket is open")
    void shouldKeepWhileOpen() {
        assertTrue(sut.isOpen());
        assertTrue(sut.isOpen());

        assertEquals(0, drops.get());
    }

    @Test
    @DisplayName("Should drop the subscription once, however many updates arrive after the close")
    void shouldDropOnce() {
        open.set(false);

        for (int i = 0; i < 100; i++) {
            assertFalse(sut.isOpen());
        }

        assertEquals(1, drops.get());
    }

    private WebSocket websocket() {
        return (WebSocket) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WebSocket.class}, (proxy, method, args) -> {
            if (method.getName().equals("isOpen")) {
                return open.get();
            }
            throw new UnsupportedOperationException(method.getName());
        });
    }
}
