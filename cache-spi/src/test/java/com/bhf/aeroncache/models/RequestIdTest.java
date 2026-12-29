package com.bhf.aeroncache.models;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import org.agrona.DirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RequestIdTest {

    @Test
    @DisplayName("Should give the same bytes for an id set as text and one read as bytes")
    void shouldGiveBytesForEitherForm() {
        var fromText = new RequestId();
        fromText.setRequestId("id-é★");
        var fromBytes = new RequestId();
        fromBytes.wrapRequestId(utf8("id-é★"));

        assertEquals("id-é★", text(fromText.asBytes()));
        assertEquals("id-é★", text(fromBytes.asBytes()));
        assertEquals("id-é★", fromText.getRequestId());
        assertEquals("id-é★", fromBytes.getRequestId());
    }

    @Test
    @DisplayName("Should give the current id's bytes after being reused for a shorter or empty id")
    void shouldNotKeepBytesOfAnEarlierId() {
        var requestId = new RequestId();
        requestId.wrapRequestId(utf8("a-long-request-id"));
        requestId.asBytes();

        requestId.wrapRequestId(utf8("b"));
        assertEquals("b", text(requestId.asBytes()));

        requestId.setRequestId("cd");
        assertEquals("cd", text(requestId.asBytes()));

        requestId.clear();
        assertEquals(0, requestId.asBytes().capacity());
    }

    @Test
    @DisplayName("Should give no bytes for an id that was never set")
    void shouldGiveNoBytesWhenUnset() {
        assertEquals(0, new RequestId().asBytes().capacity());
    }

    private static DirectBuffer utf8(String text) {
        return new UnsafeBuffer(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(DirectBuffer bytes) {
        return bytes.getStringWithoutLengthUtf8(0, bytes.capacity());
    }

    @Test
    @DisplayName("Should keep the bytes of an id set as a String, and still give the String back")
    void shouldKeepEncodedBytes() {
        var requestId = new RequestId();
        requestId.setRequestId("id-é★");
        assertFalse(requestId.isByteBacked());
        requestId.asBytes();

        assertTrue(requestId.isByteBacked());
        assertEquals("id-é★", requestId.getRequestId());
        var copy = new RequestId();
        copy.copyFrom(requestId);
        assertEquals("id-é★", copy.getRequestId());
        assertEquals("id-é★", text(copy.asBytes()));
    }
}
