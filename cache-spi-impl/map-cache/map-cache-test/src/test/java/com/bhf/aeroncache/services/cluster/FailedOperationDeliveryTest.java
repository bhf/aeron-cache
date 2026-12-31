package com.bhf.aeroncache.services.cluster;

import com.bhf.aeroncache.application.TestUtils;
import com.bhf.aeroncache.codecs.request.CacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCacheRequestEncoder;
import com.bhf.aeroncache.codecs.request.ReusableStringCountersCacheRequestEncoder;
import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.ReusableLong;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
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
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which sessions are sent an add, remove, clear or delete that succeeds or fails, using the real subscription service. */
class FailedOperationDeliveryTest {

    private static final ReusableString CACHE_ID = ReusableString.build("cache");
    private static final ReusableString KEY = ReusableString.build("key");
    private static final Header HEADER = new Header(0, 0);

    private final CacheRequestEncoder<ReusableString, ReusableString, ReusableString> encoder =
            new ReusableStringCacheRequestEncoder();
    private final MutableDirectBuffer requestBuffer = new ExpandableArrayBuffer();

    private SBEDecodingCacheClusterService<ReusableString, ReusableString, ReusableString> sut;
    private ClientSession requester;
    private ClientSession subscriber;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        sut = new SBEDecodingCacheClusterService<>("node0", mock(CacheTracingService.class),
                com.bhf.aeroncache.services.TestUtils.getCacheManagerFactory());
        sut.onStart(TestUtils.getMockedCluster(), null);
        sut.countersSubscriptionService = mock(CacheSubscriptionService.class);
        sut.subscriptionService = subscriptionService();
        sut.patchSubscriptionService = subscriptionService();
        requester = session(1L);
        subscriber = session(2L);

        send(requester, encoder.encodeCreateCacheRequest("create", CACHE_ID, requestBuffer));
        send(requester, encoder.encodeAddCacheEntry("add", CACHE_ID, KEY, ReusableString.build("value"), 0, requestBuffer));
        send(subscriber, encoder.encodeCacheSubscribe("subscribe", List.of(CACHE_ID), false, requestBuffer));
        clearInvocations(requester, subscriber);
    }

    @Test
    @DisplayName("Should send an add to subscribers only when it succeeds")
    void shouldSendOnlySuccessfulAdd() {
        // Arrange
        add(CACHE_ID, "value2");
        verifyMessages(requester, 1);
        verifyMessages(subscriber, 1);
        delete();
        clearInvocations(requester, subscriber);

        // Act - this add fails, as the cache has gone.
        add(CACHE_ID, "value3");

        // Assert
        verifyMessages(subscriber, 0);
        verifyMessages(requester, 1);
    }

    @Test
    @DisplayName("Should send a counter add to subscribers only when it succeeds")
    void shouldSendOnlySuccessfulCounterAdd() {
        // Arrange
        sut.countersSubscriptionService = subscriptionService();
        var countersEncoder = new ReusableStringCountersCacheRequestEncoder();
        var counterValue = new ReusableLong();
        counterValue.copyFrom(1L);
        send(subscriber, countersEncoder.encodeCacheSubscribe("subscribe", List.of(CACHE_ID), false, requestBuffer));
        clearInvocations(requester, subscriber);

        // Act - this add fails, as the counter cache was never created.
        send(requester, countersEncoder.encodeAddCacheEntry("add", CACHE_ID, KEY, counterValue, 0, requestBuffer));

        // Assert
        verifyMessages(subscriber, 0);
        verifyMessages(requester, 1);
    }

    @Test
    @DisplayName("Should not send an earlier add's patch to patch subscribers when an add fails")
    void shouldNotSendEarlierPatchWhenAddFails() {
        // Arrange
        var missingCacheId = ReusableString.build("missing");
        var patchSubscriber = session(3L);
        send(patchSubscriber, encoder.encodeCacheSubscribe("subscribe", List.of(CACHE_ID, missingCacheId), Arrays.asList(null, null),
                List.of(SubscriptionMode.PATCH, SubscriptionMode.PATCH), false, requestBuffer));
        add(CACHE_ID, "{\"a\":1}");
        add(CACHE_ID, "{\"a\":2}");
        clearInvocations(requester, patchSubscriber);

        // Act
        add(missingCacheId, "{\"a\":3}");

        // Assert
        verifyMessages(patchSubscriber, 0);
        verifyMessages(requester, 1);
    }

    @Test
    @DisplayName("Should send a remove to subscribers only when it succeeds")
    void shouldSendOnlySuccessfulRemove() {
        // Act - the second remove fails, as the key has gone.
        remove();
        remove();

        // Assert
        verifyMessages(requester, 2);
        verifyMessages(subscriber, 1);
    }

    @Test
    @DisplayName("Should send a delete to subscribers only when it succeeds")
    void shouldSendOnlySuccessfulDelete() {
        // Act - the second delete fails, as the cache has gone.
        delete();
        delete();

        // Assert
        verifyMessages(requester, 2);
        verifyMessages(subscriber, 1);
    }

    @Test
    @DisplayName("Should send a clear to subscribers only when it succeeds")
    void shouldSendOnlySuccessfulClear() {
        // Arrange
        clear();
        delete();
        verifyMessages(subscriber, 2);
        clearInvocations(requester, subscriber);

        // Act - this clear fails, as the cache has gone.
        clear();

        // Assert
        verifyMessages(requester, 1);
        verifyMessages(subscriber, 0);
    }

    private void add(ReusableString cacheId, String value) {
        send(requester, encoder.encodeAddCacheEntry("add", cacheId, KEY, ReusableString.build(value), 0, requestBuffer));
    }

    private void remove() {
        send(requester, encoder.encodeRemoveCacheEntry("remove", CACHE_ID, KEY, requestBuffer));
    }

    private void clear() {
        send(requester, encoder.encodeClearCache("clear", CACHE_ID, requestBuffer));
    }

    private void delete() {
        send(requester, encoder.encodeDeleteCache("delete", CACHE_ID, requestBuffer));
    }

    private void send(ClientSession session, int length) {
        sut.onSessionMessage(session, 1L, requestBuffer, 0, length, HEADER);
    }

    private static <V extends Reusable<?>> CacheSubscriptionService<ReusableString, ReusableString, V> subscriptionService() {
        return new CacheSubscriptionServiceImpl<>(new BusySpinIdleStrategy(),
                new CacheSubscriptionResult<>(new ReusableString()), new CacheUnsubscribeResult<>(new ReusableString()),
                ReusableString::new, ReusableString::new, new NoOpSubscriptionServiceMetrics());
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
