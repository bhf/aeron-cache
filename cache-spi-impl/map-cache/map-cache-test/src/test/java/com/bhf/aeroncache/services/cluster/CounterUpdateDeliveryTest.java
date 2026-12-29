package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.application.TestUtils;
import com.bhf.aeroncache.codecs.request.CacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.CountersCacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.RegularStringCacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCountersCacheRequestEncoder;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.CacheUnsubscribeResult;
import com.bhf.aeroncache.services.subscription.CacheSubscriptionService;
import com.bhf.aeroncache.services.subscription.CacheSubscriptionServiceImpl;
import com.bhf.aeroncache.services.subscription.metrics.NoOpSubscriptionServiceMetrics;
import com.bhf.aeroncache.services.tracing.CacheTracingService;
import com.bhf.aeroncache.types.ReusableString;
import io.aeron.cluster.service.ClientSession;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import org.agrona.ExpandableArrayBuffer;
import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.BusySpinIdleStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How many messages each session is sent for a counter change, using the real subscription service. A gateway
 * shares one session between its commands and its subscriptions, so a second message to the requesting session
 * reaches that gateway's subscribers as a duplicate update.
 */
class CounterUpdateDeliveryTest {

    private static final ReusableString CACHE_ID = ReusableString.build("counters");
    private static final ReusableString COUNTER_ID = ReusableString.build("hits");
    private static final Header HEADER = new Header(0, 0);

    private final CountersCacheRequestEncoder<ReusableString, ReusableString, ReusableLong> countersEncoder =
            new ReusableStringCountersCacheRequestEncoder();
    @SuppressWarnings("rawtypes")
    private final CacheRequestEncoder bulkEncoder = new RegularStringCacheRequestEncoder();
    private final MutableDirectBuffer requestBuffer = new ExpandableArrayBuffer();

    private SBEDecodingCacheClusterService<ReusableString, ReusableString, ReusableString> sut;
    private ClientSession requester;
    private ClientSession otherSubscriber;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        sut = new SBEDecodingCacheClusterService<>("node0", mock(CacheTracingService.class),
                com.bhf.aeroncache.services.TestUtils.getCacheManagerFactory());
        sut.onStart(TestUtils.getMockedCluster(), null);
        sut.subscriptionService = mock(CacheSubscriptionService.class);
        sut.countersSubscriptionService = new CacheSubscriptionServiceImpl<>(new BusySpinIdleStrategy(),
                new CacheSubscriptionResult<>(new ReusableString()), new CacheUnsubscribeResult<>(new ReusableString()),
                ReusableString::new, ReusableString::new, new NoOpSubscriptionServiceMetrics());
        requester = session(1L);
        otherSubscriber = session(2L);

        var initialValue = new ReusableLong();
        initialValue.copyFrom(10L);
        send(requester, countersEncoder.encodeCreateCacheRequest("create", CACHE_ID, requestBuffer));
        send(requester, countersEncoder.encodeAddCacheEntry("add", CACHE_ID, COUNTER_ID, initialValue, 0, requestBuffer));
        clearInvocations(requester);
    }

    @ParameterizedTest
    @EnumSource(value = BulkOperationType.class, names = {"INCREMENT_COUNTER", "DECREMENT_COUNTER", "SET_COUNTER"})
    @DisplayName("Should send a counter change once to the requesting session and once to every other subscriber")
    void shouldSendCounterChangeOncePerSession(BulkOperationType operation) {
        // Arrange
        subscribe(requester);
        subscribe(otherSubscriber);

        // Act
        send(requester, encodeCounterRequest(operation, COUNTER_ID));

        // Assert
        verifyMessages(requester, 1);
        verifyMessages(otherSubscriber, 1);
    }

    @ParameterizedTest
    @EnumSource(value = BulkOperationType.class, names = {"INCREMENT_COUNTER", "DECREMENT_COUNTER", "SET_COUNTER"})
    @DisplayName("Should send a failed counter change to the requesting session only")
    void shouldNotSendFailedCounterChangeToSubscribers(BulkOperationType operation) {
        // Arrange
        subscribe(otherSubscriber);

        // Act - change a counter that doesn't exist, in the subscribed cache.
        send(requester, encodeCounterRequest(operation, ReusableString.build("unknown-counter")));

        // Assert
        verifyMessages(requester, 1);
        verifyMessages(otherSubscriber, 0);
    }

    @ParameterizedTest
    @EnumSource(value = BulkOperationType.class, names = {"INCREMENT_COUNTER", "DECREMENT_COUNTER", "SET_COUNTER"})
    @DisplayName("Should send a bulk counter change to every subscriber, including the requesting session")
    void shouldSendBulkCounterChangeToSubscribers(BulkOperationType operation) {
        // Arrange
        subscribe(requester);
        subscribe(otherSubscriber);

        // Act
        send(requester, encodeBulkRequest(operation, COUNTER_ID.value()));

        // Assert - the bulk response doesn't carry the counter update, so the requester gets both.
        verifyMessages(requester, 2);
        verifyMessages(otherSubscriber, 1);
    }

    @ParameterizedTest
    @EnumSource(value = BulkOperationType.class, names = {"INCREMENT_COUNTER", "DECREMENT_COUNTER", "SET_COUNTER"})
    @DisplayName("Should not send a failed bulk counter change to subscribers")
    void shouldNotSendFailedBulkCounterChange(BulkOperationType operation) {
        // Arrange
        subscribe(otherSubscriber);

        // Act - change a counter that doesn't exist, in the subscribed cache.
        send(requester, encodeBulkRequest(operation, "unknown-counter"));

        // Assert
        verifyMessages(requester, 1);
        verify(otherSubscriber, never()).offer(any(DirectBuffer.class), anyInt(), anyInt());
    }

    private int encodeCounterRequest(BulkOperationType operation, ReusableString counterId) {
        return switch (operation) {
            case INCREMENT_COUNTER -> countersEncoder.encodeIncrementCounterRequest("req", CACHE_ID, counterId, 5L, 0, requestBuffer);
            case DECREMENT_COUNTER -> countersEncoder.encodeDecrementCounterRequest("req", CACHE_ID, counterId, 5L, 0, requestBuffer);
            case SET_COUNTER -> countersEncoder.encodeSetCounterRequest("req", CACHE_ID, counterId, 5L, 0, requestBuffer);
            default -> throw new IllegalArgumentException("Not a counter change: " + operation);
        };
    }

    private int encodeBulkRequest(BulkOperationType operation, String counterId) {
        var op = new CacheOperationRequest(operation, 0, 5L, "op", CACHE_ID.value(), counterId, null);
        return bulkEncoder.encodeBulkOperations("bulk", new BulkCacheOpsRequest("bulk", List.of(op)), requestBuffer);
    }

    private void subscribe(ClientSession session) {
        send(session, countersEncoder.encodeCacheSubscribe("subscribe", List.of(CACHE_ID), false, requestBuffer));
        clearInvocations(session);
    }

    private void send(ClientSession session, int length) {
        sut.onSessionMessage(session, 1L, requestBuffer, 0, length, HEADER);
    }

    private static ClientSession session(long id) {
        var session = mock(ClientSession.class);
        when(session.id()).thenReturn(id);
        when(session.offer(any(DirectBuffer.class), anyInt(), anyInt())).thenReturn(1L);
        return session;
    }

    private static void verifyMessages(ClientSession session, int count) {
        verify(session, times(count)).offer(any(DirectBuffer.class), anyInt(), anyInt());
    }
}
