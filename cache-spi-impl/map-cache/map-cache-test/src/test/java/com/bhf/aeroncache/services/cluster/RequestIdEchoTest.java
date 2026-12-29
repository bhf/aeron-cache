package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.codecs.request.ReusableStringCacheRequestEncoder;
import com.bhf.aeroncache.codecs.response.ReusableStringCacheResponseDecoder;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.*;
import com.bhf.aeroncache.services.TestUtils;
import com.bhf.aeroncache.services.cachemanager.DefaultCacheManagerFactory;
import com.bhf.aeroncache.services.tracing.CacheTracingService;
import com.bhf.aeroncache.types.ReusableString;
import com.bhf.aeroncache.utils.SupplierUtils;
import io.aeron.cluster.service.ClientSession;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Checks the request ids on messages the cache sends, holding its data either as strings or as bytes. */
class RequestIdEchoTest {

    private static final String CACHE_ID = "cache";
    private static final Header HEADER = new Header(0, 0);

    private final ReusableStringCacheRequestEncoder encoder = new ReusableStringCacheRequestEncoder();
    private final ReusableStringCacheResponseDecoder decoder = new ReusableStringCacheResponseDecoder();
    private final MutableDirectBuffer requestBuffer = new ExpandableArrayBuffer();
    private final List<DirectBuffer> requesterFrames = new ArrayList<>();
    private final List<DirectBuffer> subscriberFrames = new ArrayList<>();
    private final ClientSession requester = session(1L, requesterFrames);
    private final ClientSession subscriber = session(2L, subscriberFrames);
    private SBEDecodingCacheClusterService<?, ?, ?> sut;

    @ParameterizedTest
    @ValueSource(strings = {"string", "bytes"})
    @DisplayName("Should send subscribers each bulk operation's own id, and the requester both kinds")
    void shouldEchoBulkOperationIds(String representation) {
        // Arrange
        start(representation);
        subscribe();
        var operations = List.of(
                new CacheOperationRequest(BulkOperationType.ADD_ITEM, 0, 0, "op-add-★", CACHE_ID, "key", "value"),
                new CacheOperationRequest(BulkOperationType.GET_ITEM, 0, 0, "op-get", CACHE_ID, "key", ""),
                new CacheOperationRequest(BulkOperationType.REMOVE_ITEM, 0, 0, "op-remove", CACHE_ID, "key", ""),
                new CacheOperationRequest(BulkOperationType.CLEAR_CACHE, 0, 0, "op-clear", CACHE_ID, "", ""));

        // Act
        send(requester, encoder.encodeBulkOperations("bulk-id", new BulkCacheOpsRequest("bulk-id", operations), requestBuffer));

        // Assert
        var result = new BulkCacheOpsResult<>(SupplierUtils.stringSupplier, SupplierUtils.stringSupplier, SupplierUtils.stringSupplier);
        var operationResults = TestUtils.decodeBulkOpsFrames(requesterFrames, decoder, result);
        assertEquals("bulk-id", result.getRequestId());
        assertEquals(List.of("op-add-★", "op-get", "op-remove", "op-clear"),
                operationResults.stream().map(CacheOperationResultDetails::getRequestId).toList());

        assertEquals(3, subscriberFrames.size());
        var added = new CacheEntryUpdateResult<>(new ReusableString(), new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryUpdated(subscriberFrames.get(0), 0, added);
        assertEquals("op-add-★", added.getRequestId());
        assertEquals("op-remove", removedRequestId(subscriberFrames.get(1)));
        var cleared = new ClearCacheResult<>(new ReusableString());
        decoder.decodeCacheCleared(subscriberFrames.get(2), 0, cleared);
        assertEquals("op-clear", cleared.getRequestId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"string", "bytes"})
    @DisplayName("Should send subscribers an id made from the timer when an entry expires")
    void shouldSendTimerIdOnExpiry(String representation) {
        // Arrange
        long correlationId = start(representation);
        subscribe();
        subscriberFrames.clear();

        // Act
        sut.onTimerEvent(correlationId, 2L);

        // Assert
        assertEquals(1, subscriberFrames.size());
        assertEquals("timer-" + correlationId, removedRequestId(subscriberFrames.get(0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"string", "bytes"})
    @DisplayName("Should echo the request id on batched reads and subscriptions")
    void shouldEchoIdOnBatchedReads(String representation) {
        // Arrange
        start(representation);

        // Act + Assert
        send(requester, encoder.encodeGetCacheEntries("entries-id", ReusableString.build(CACHE_ID), requestBuffer));
        var entries = new GetAllCacheEntriesResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        decoder.decodeAllCacheEntriesResult(requesterFrames.getLast(), 0, entries);
        assertEquals("entries-id", entries.getRequestId());

        send(requester, encoder.encodeGetAllTimers("timers-id", requestBuffer));
        var timers = new AllTimersResult<ReusableString, ReusableString>();
        decoder.decodeAllTimersResult(requesterFrames.getLast(), 0, timers);
        assertEquals("timers-id", timers.getRequestId());

        send(requester, encodeSubscribe());
        var subscribed = new CacheSubscriptionResult<ReusableString, ReusableString, ReusableString>(new ReusableString());
        decoder.decodeCacheSubscribeResult(requesterFrames.getLast(), 0, subscribed);
        assertEquals("subscribe-id", subscribed.getRequestId());
    }

    /** Start a service holding one cache with one expiring entry, and return the entry's timer correlation id. */
    private long start(String representation) {
        var cluster = TestUtils.getMockedCluster();
        var correlationIds = new ArrayList<Long>();
        when(cluster.scheduleTimer(anyLong(), anyLong())).thenAnswer(call -> correlationIds.add(call.getArgument(0)));
        String previous = System.getProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY);
        System.setProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY, representation);
        try {
            sut = new SBEDecodingCacheClusterService<>("node0", mock(CacheTracingService.class), new DefaultCacheManagerFactory());
        } finally {
            if (previous == null) {
                System.clearProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY);
            } else {
                System.setProperty(DefaultCacheManagerFactory.VALUE_REPR_PROPERTY, previous);
            }
        }
        sut.onStart(cluster, null);

        send(requester, encoder.encodeCreateCacheRequest("create", ReusableString.build(CACHE_ID), requestBuffer));
        send(requester, encoder.encodeAddCacheEntry("add", ReusableString.build(CACHE_ID), ReusableString.build("expiring"),
                ReusableString.build("value"), 10L, requestBuffer));
        requesterFrames.clear();
        return correlationIds.getFirst();
    }

    private void subscribe() {
        send(subscriber, encodeSubscribe());
        subscriberFrames.clear();
    }

    private int encodeSubscribe() {
        return encoder.encodeCacheSubscribe("subscribe-id", List.of(ReusableString.build(CACHE_ID)),
                Collections.singletonList(null), List.of(SubscriptionMode.FULL), false, requestBuffer);
    }

    private String removedRequestId(DirectBuffer frame) {
        var removed = new RemoveCacheEntryResult<>(new ReusableString(), new ReusableString());
        decoder.decodeCacheEntryRemoved(frame, 0, removed);
        return removed.getRequestId();
    }

    private void send(ClientSession session, int length) {
        sut.onSessionMessage(session, 1L, requestBuffer, 0, length, HEADER);
    }

    private static ClientSession session(long id, List<DirectBuffer> frames) {
        var session = mock(ClientSession.class);
        when(session.id()).thenReturn(id);
        when(session.offer(any(DirectBuffer.class), anyInt(), anyInt())).thenAnswer(call -> {
            int length = call.getArgument(2);
            var copy = new byte[length];
            call.<DirectBuffer>getArgument(0).getBytes(call.<Integer>getArgument(1), copy);
            frames.add(new UnsafeBuffer(copy));
            return 1L;
        });
        return session;
    }
}
