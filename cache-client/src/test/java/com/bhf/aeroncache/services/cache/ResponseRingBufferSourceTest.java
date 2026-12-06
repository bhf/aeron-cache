package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.utils.RingBufferUtils;
import io.aeron.cluster.client.EgressListener;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.concurrent.ringbuffer.RingBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ResponseRingBufferSourceTest {

    @Mock
    EgressListener decoder;

    @Test
    @HappyPath
    @DisplayName("Should decode each response ring buffer message through the delegate egress listener")
    void shouldDecodeResponseMessages() {
        // Arrange
        RingBuffer rb = RingBufferUtils.buildRingbuffer(4096);
        var payload = "response".getBytes(StandardCharsets.UTF_8);
        rb.write(RingBufferAeronCacheClusterListener.MSG_TYPE_ID, new UnsafeBuffer(payload), 0, payload.length);
        var source = new ResponseRingBufferSource(rb, decoder, 10);

        // Act
        var decoded = source.poll();

        // Assert
        assertEquals(1, decoded);
        verify(decoder).onMessage(eq(0L), eq(0L), any(), anyInt(), eq(payload.length), isNull());
    }

    @Test
    @DisplayName("Should drop messages whose type id is not the raw egress message type")
    void shouldDropUnexpectedTypeIds() {
        // Arrange
        RingBuffer rb = RingBufferUtils.buildRingbuffer(4096);
        var payload = "unexpected".getBytes(StandardCharsets.UTF_8);
        rb.write(RingBufferAeronCacheClusterListener.MSG_TYPE_ID + 1, new UnsafeBuffer(payload), 0, payload.length);
        var source = new ResponseRingBufferSource(rb, decoder, 10);

        // Act
        var decoded = source.poll();

        // Assert
        assertEquals(1, decoded);
        verify(decoder, never()).onMessage(anyLong(), anyLong(), any(), anyInt(), anyInt(), any());
    }
}
