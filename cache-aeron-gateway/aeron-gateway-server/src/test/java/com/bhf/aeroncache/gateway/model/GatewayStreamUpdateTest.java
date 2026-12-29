package com.bhf.aeroncache.gateway.model;

import com.bhf.aeroncache.events.CacheUpdateEvent.EventType;
import com.bhf.aeroncache.models.RequestId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayStreamUpdateTest {

    private final GatewayStreamUpdate update = new GatewayStreamUpdate();

    @Test
    @DisplayName("Should encode a repeated String request id once, and follow every change of id")
    void shouldFollowRequestId() {
        set("snapshot");
        update.requestId().asBytes();
        set("snapshot");
        assertTrue(update.requestId().isByteBacked(), "the encoded id should be kept for the next update");
        assertId("snapshot");

        set("other");
        assertId("other");

        var live = new RequestId();
        live.setRequestId("live");
        update.set(null, EventType.ADD_ITEM, null, null, live);
        assertId("live");
        set("other");
        assertId("other");
        set(null);
        assertId("");
    }

    private void set(String requestId) {
        update.set(null, EventType.ADD_ITEM, null, null, requestId);
    }

    private void assertId(String expected) {
        assertEquals(expected, update.requestId().getRequestId());
        var bytes = update.requestId().asBytes();
        assertEquals(expected, bytes.getStringWithoutLengthUtf8(0, bytes.capacity()));
    }
}
