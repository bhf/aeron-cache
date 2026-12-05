package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseDecoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseEncoder;
import com.bhf.aeroncache.handlers.ClusterSessionEventHandler;
import com.bhf.aeroncache.models.results.AddCacheEntryResult;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CreateCacheResult;
import com.bhf.aeroncache.models.results.GetCacheEntryResult;
import com.bhf.aeroncache.services.cacheclient.MapCacheClientSchemDetailsProvider;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.cluster.codecs.EventCode;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.BackoffIdleStrategy;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.concurrent.ringbuffer.OneToOneRingBuffer;
import org.agrona.concurrent.ringbuffer.RingBuffer;
import org.agrona.concurrent.ringbuffer.RingBufferDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Verifies that {@link RingBufferAeronCacheClusterListener} publishes raw egress messages onto a ring buffer in a
 * form that the existing {@link AeronCacheClusterListener} can decode when draining that ring buffer (as a separate
 * decoding thread would). Messages are encoded with the real map-cache SBE encoder and decoded with the real decoder.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings("unchecked")
class RingBufferAeronCacheClusterListenerTest {

    private static final int RING_BUFFER_CAPACITY = 64 * 1024;
    // Non-zero so we prove the listener honours the egress offset rather than assuming 0
    private static final int EGRESS_OFFSET = 37;

    @Mock
    private ClusterSessionEventHandler sessionEventHandler;

    @Mock
    private CacheResponseHandler<ReusableString, ReusableString, ReusableString> cacheCallbacks;

    private final ReusableStringCacheResponseEncoder encoder = new ReusableStringCacheResponseEncoder();
    private final MutableDirectBuffer encodeBuffer = new ExpandableArrayBuffer();
    private final MutableDirectBuffer egressBuffer = new ExpandableArrayBuffer();

    private RingBuffer ringBuffer;
    private RingBufferAeronCacheClusterListener publishingListener;
    private AeronCacheClusterListener<ReusableString, ReusableString, ReusableString> decodingListener;

    @BeforeEach
    void setup() {
        ringBuffer = new OneToOneRingBuffer(new UnsafeBuffer(
                ByteBuffer.allocateDirect(RING_BUFFER_CAPACITY + RingBufferDescriptor.TRAILER_LENGTH)));
        publishingListener = new RingBufferAeronCacheClusterListener(sessionEventHandler, ringBuffer, new BackoffIdleStrategy());

        decodingListener = new AeronCacheClusterListener<>(new ReusableStringCacheResponseDecoder(),
                new MapCacheClientSchemDetailsProvider(), ReusableString::new, ReusableString::new, ReusableString::new);
        decodingListener.setCacheResultsCallbacks(cacheCallbacks);
    }

    @Test
    @DisplayName("Should publish encoded egress messages to the ring buffer for the existing listener to decode in order")
    void shouldPublishToRingBufferAndDecodeWithExistingListener() {
        // Arrange - results are reused flyweights, so snapshot their contents as each callback fires
        List<String> decoded = new ArrayList<>();
        doAnswer(inv -> {
            CreateCacheResult<ReusableString> r = inv.getArgument(0);
            decoded.add("created:" + r.getCacheId().value() + ":" + r.getRequestId() + ":" + r.getStatus());
            return null;
        }).when(cacheCallbacks).handleCacheCreated(any());
        doAnswer(inv -> {
            AddCacheEntryResult<ReusableString, ReusableString> r = inv.getArgument(0);
            decoded.add("added:" + r.getCacheId().value() + ":" + r.getEntryKey().value() + ":" + r.getRequestId() + ":" + r.getStatus());
            return null;
        }).when(cacheCallbacks).handleCacheEntryCreated(any());
        doAnswer(inv -> {
            GetCacheEntryResult<ReusableString, ReusableString, ReusableString> r = inv.getArgument(0);
            decoded.add("entry:" + r.getCacheId().value() + ":" + r.getEntryKey().value() + ":" + r.getEntryValue().value() + ":" + r.getRequestId() + ":" + r.getStatus());
            return null;
        }).when(cacheCallbacks).handleCacheEntryResult(any());

        // Act - publish via the ring buffer listener (egress thread)
        publish(encodeCacheCreated("cache-1", "req-1"));
        publish(encodeAddEntry("cache-1", "key-1", "req-2"));
        publish(encodeGetEntry("cache-1", "key-1", "value-1", "req-3"));
        publish(encodeCacheCreated("cache-2", "req-4"));

        // Assert - nothing decoded until the ring buffer is drained
        verifyNoInteractions(cacheCallbacks);
        assertTrue(ringBuffer.size() > 0);

        // Act - drain the ring buffer with the existing listener (decoder thread)
        int read = ringBuffer.read((msgTypeId, buffer, index, length) -> {
            assertEquals(RingBufferAeronCacheClusterListener.MSG_TYPE_ID, msgTypeId);
            decodingListener.onMessage(0L, 0L, buffer, index, length, null);
        });

        // Assert
        assertEquals(4, read);
        assertEquals(0, ringBuffer.size());
        assertEquals(List.of(
                "created:cache-1:req-1:SUCCESS",
                "added:cache-1:key-1:req-2:SUCCESS",
                "entry:cache-1:key-1:value-1:req-3:SUCCESS",
                "created:cache-2:req-4:SUCCESS"
        ), decoded);
    }

    @Test
    @DisplayName("Should drop a message larger than the ring buffer max message length")
    void shouldDropOversizedMessage() {
        // Arrange
        var length = ringBuffer.maxMsgLength() + 1;
        var oversized = new UnsafeBuffer(new byte[length]);

        // Act
        publishingListener.onMessage(1L, 0L, oversized, 0, length, null);

        // Assert
        assertEquals(0, ringBuffer.size());
    }

    @Test
    @DisplayName("Should delegate session and new-leader events to the supplied session event handler")
    void shouldDelegateSessionEvents() {
        // Act
        publishingListener.onSessionEvent(1L, 2L, 3L, 4, EventCode.OK, "detail");
        publishingListener.onNewLeader(2L, 3L, 4, "endpoints");

        // Assert
        verify(sessionEventHandler).handleSessionEvent(1L, 2L, 3L, 4, EventCode.OK, "detail");
        verify(sessionEventHandler).handleNewLeader(2L, 3L, 4, "endpoints");
        assertEquals(0, ringBuffer.size());
    }

    private void publish(int length) {
        egressBuffer.putBytes(EGRESS_OFFSET, encodeBuffer, 0, length);
        publishingListener.onMessage(1L, 0L, egressBuffer, EGRESS_OFFSET, length, null);
    }

    private int encodeCacheCreated(String cacheId, String requestId) {
        var result = new CreateCacheResult<>(new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(requestId);
        return encoder.encodeCacheCreationResult(ReusableString.build(cacheId), result, encodeBuffer);
    }

    private int encodeAddEntry(String cacheId, String key, String requestId) {
        var result = new AddCacheEntryResult<>(new ReusableString(), new ReusableString());
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(requestId);
        return encoder.encodeAddCacheEntryResult(ReusableString.build(cacheId), ReusableString.build(key), result, encodeBuffer);
    }

    private int encodeGetEntry(String cacheId, String key, String value, String requestId) {
        var result = new GetCacheEntryResult<>(new ReusableString(), ReusableString.build(key), ReusableString.build(value));
        result.setStatus(CacheOperationStatus.SUCCESS);
        result.setRequestId(requestId);
        return encoder.encodeCacheEntryResult(ReusableString.build(cacheId), result, encodeBuffer);
    }
}
