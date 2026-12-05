package com.bhf.aeroncache.services.cache;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.annotations.HappyPath;
import com.bhf.aeroncache.models.bulk.requests.BulkCacheOpsRequest;
import com.bhf.aeroncache.models.bulk.requests.BulkOperationType;
import com.bhf.aeroncache.models.bulk.requests.CacheOperationRequest;
import com.bhf.aeroncache.services.cache.impl.RBCacheRequestPublisher;
import com.bhf.aeroncache.services.cache.impl.RBCountersRequestPublisher;
import com.bhf.aeroncache.services.cluster.impl.ClusterMessagePublisher;
import com.bhf.aeroncache.utils.RingBufferUtils;
import org.agrona.concurrent.IdleStrategy;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CacheClientAgentTest {

    CacheClientAgent sut;

    @Mock
    AeronCache cluster;
    @Mock
    IdleStrategy idleStrategy;
    ClusterMessagePublisher publisher;
    ClusterMessagePublisher countersPublisher;
    ManyToOneRingBuffer rb;

    @BeforeEach
    void setup() {
        publisher = Mockito.mock(ClusterMessagePublisher.class);
        countersPublisher = Mockito.mock(ClusterMessagePublisher.class);
        rb = RingBufferUtils.buildRingbuffer(4096);
        sut = new CacheClientAgent(cluster, new RingBufferInboundCacheRequestSource(rb, publisher, countersPublisher),
                idleStrategy, "AeronCache-CacheClient-Agent", true, true);
    }

    @Test
    @DisplayName("Should poll egress and idle as part of a single duty cycle")
    void shouldPollEgressAndIdleInDutyCycle() {
        // Act
        sut.runSingleCycle();

        // Assert
        verify(cluster, atMostOnce()).pollEgress();
        verify(idleStrategy, atMostOnce()).idle();
    }

    @Test
    @DisplayName("Should send KeepAlive based on time")
    void shouldSendKeepAliveBasedOnTime() {
        // Arrange
        sut.setLastKeepAlive(0);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(cluster, atMostOnce()).sendKeepAlive();
        assertTrue(sut.getLastKeepAlive() > 0);
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish create cache request via Publisher only once")
    @MethodSource("provideCreateCacheParams")
    void shouldPublishCreateCacheRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.sendCreateCache(requestId, cacheId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).sendCreateCache(requestId, cacheId);
    }

    public static Stream<Arguments> provideCreateCacheParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish add cache entry request via Publisher only once")
    @MethodSource("provideAddCacheEntryParams")
    void shouldPublishAddCacheEntryRequest(String requestId, String cacheId, String key, String value) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.addCacheEntry(requestId, cacheId, key, value, 123);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).addCacheEntry(requestId, cacheId, key, value, 123);
    }

    public static Stream<Arguments> provideAddCacheEntryParams() {
        return Stream.of(
                Arguments.of("", "testCacheId", "key", "value"),
                Arguments.of("requestID", "testCacheId", "key", "value"),
                Arguments.of(UUID.randomUUID().toString(), "123L", "key", "value"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish get cache entry request via Publisher only once")
    @MethodSource("provideGetCacheEntryParams")
    void shouldPublishGetCacheEntryRequest(String requestId, String cacheId, String key) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.getCacheEntry(requestId, cacheId, key);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).getCacheEntry(requestId, cacheId, key);
    }

    public static Stream<Arguments> provideGetCacheEntryParams() {
        return Stream.of(
                Arguments.of("", "testCacheId", "key"),
                Arguments.of("requestID", "testCacheId", "key"),
                Arguments.of(UUID.randomUUID().toString(), "123L", "key"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish clear cache request via Publisher only once")
    @MethodSource("provideClearCacheParams")
    void shouldPublishClearCacheRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.clearCache(requestId, cacheId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).clearCache(requestId, cacheId);
    }

    public static Stream<Arguments> provideClearCacheParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"),
                Arguments.of(UUID.randomUUID().toString(), "123L"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish delete cache request via Publisher only once")
    @MethodSource("provideDeleteCacheParams")
    void shouldPublishDeleteCacheRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.deleteCache(requestId, cacheId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).deleteCache(requestId, cacheId);
    }

    public static Stream<Arguments> provideDeleteCacheParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"),
                Arguments.of(UUID.randomUUID().toString(), "123L"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish get cache entries request via Publisher only once")
    @MethodSource("provideGetEntriesParams")
    void shouldPublishGetCacheEntriesRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.getCacheEntries(requestId, cacheId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).getCacheEntries(requestId, cacheId);
    }

    public static Stream<Arguments> provideGetEntriesParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"),
                Arguments.of(UUID.randomUUID().toString(), "123L"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish cache subscribe request via Publisher only once")
    @MethodSource("provideCacheSubscribeParams")
    void shouldPublishCacheSubscribeRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.sendCacheSubscribe(requestId, List.of(cacheId), false);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).sendCacheSubscribe(requestId, List.of(cacheId),
                Collections.singletonList(null), List.of(com.bhf.aeroncache.models.requests.SubscriptionMode.FULL), false);
    }

    public static Stream<Arguments> provideCacheSubscribeParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"),
                Arguments.of(UUID.randomUUID().toString(), "123L"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish cache unsubscribe request via Publisher only once")
    @MethodSource("provideCacheUnsubscribeParams")
    void shouldPublishCacheUnsubscribeRequest(String requestId, String cacheId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.sendCacheUnsubscribe(requestId, cacheId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).sendCacheUnsubscribe(requestId, cacheId);
    }

    public static Stream<Arguments> provideCacheUnsubscribeParams() {
        return Stream.of(
                Arguments.of("", "testCacheId"),
                Arguments.of("requestID", "testCacheId"),
                Arguments.of(UUID.randomUUID().toString(), "123L"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish get cache stats request via Publisher only once")
    @MethodSource("provideGetCacheStatsParams")
    void shouldPublishGetCacheStatsRequest(String requestId) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.getAllCacheStats(requestId);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).getAllCacheStats(requestId);
    }

    public static Stream<Arguments> provideGetCacheStatsParams() {
        return Stream.of(
                Arguments.of(""),
                Arguments.of("requestID"),
                Arguments.of(UUID.randomUUID().toString()));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish remove cache entry request via Publisher only once")
    @MethodSource("provideRemoveCacheEntryParams")
    void shouldPublishRemoveCacheEntryRequest(String requestId, String cacheId, String key) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.removeCacheEntry(requestId, cacheId, key);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).removeCacheEntry(requestId, cacheId, key);
    }

    public static Stream<Arguments> provideRemoveCacheEntryParams() {
        return Stream.of(
                Arguments.of("", "testCacheId", "key"),
                Arguments.of("requestID", "testCacheId", "key"),
                Arguments.of(UUID.randomUUID().toString(), "123L", "key"));
    }

    @ParameterizedTest
    @HappyPath
    @DisplayName("Should publish bulk cache ops request via Publisher only once")
    @MethodSource("provideBulkCacheOpsParams")
    void shouldPublishBulkCacheOpsRequest(String requestId, List<CacheOperationRequest> ops) {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        BulkCacheOpsRequest request = new BulkCacheOpsRequest(requestId, ops);
        requestPublisher.sendBulkOperationsRequest(requestId, request);

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).sendBulkOperationsRequest(requestId, request);
    }

    public static Stream<Arguments> provideBulkCacheOpsParams() {
        return Stream.of(
                Arguments.of("requestID", List.of(getCacheOperation(2), getCacheOperation(3))),
                Arguments.of(UUID.randomUUID().toString(), List.of(getCacheOperation(4), getCacheOperation(5))));
    }

    private static CacheOperationRequest getCacheOperation(int ordinal) {
        String opRequestId = "id-"+ordinal;
        String cacheId = "cacheId";
        String key = "key-"+ordinal;
        String value = "value";
        return new CacheOperationRequest(BulkOperationType.ADD_ITEM, 0, 0, opRequestId, cacheId, key, value);
    }

    @Test
    @HappyPath
    @DisplayName("Should publish cancel item removal request via Publisher only once")
    void shouldPublishCancelItemRemovalRequest() {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.cancelItemRemoval("requestID", "testCacheId", "key");

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).cancelItemRemoval("requestID", "testCacheId", "key");
    }

    @Test
    @HappyPath
    @DisplayName("Should publish patch value request via Publisher only once")
    void shouldPublishPatchValueRequest() {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.patchValue("requestID", "testCacheId", "key", "value");

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).patchValue("requestID", "testCacheId", "key", "value");
    }

    @Test
    @HappyPath
    @DisplayName("Should publish get all timers request via Publisher only once")
    void shouldPublishGetAllTimersRequest() {
        // Arrange
        RBCacheRequestPublisher requestPublisher = new RBCacheRequestPublisher(rb);
        requestPublisher.getAllTimers("requestID");

        // Act
        sut.runSingleCycle();

        // Assert
        verify(publisher, times(1)).getAllTimers("requestID");
    }

    @Test
    @DisplayName("Should ignore an unknown message type without touching either publisher")
    void shouldIgnoreUnknownMessageType() {
        // Arrange - an id outside the known request message types
        var payload = new org.agrona.concurrent.UnsafeBuffer(new byte[8]);
        while (!rb.write(9_999, payload, 0, payload.capacity())) {
        }

        // Act
        sut.runSingleCycle();

        // Assert
        verifyNoInteractions(publisher);
        verifyNoInteractions(countersPublisher);
    }

    @Test
    @HappyPath
    @DisplayName("Should decode every counter-domain request and route it to the counters Publisher")
    void shouldRouteCounterDomainRequests() {
        // Arrange
        RBCountersRequestPublisher counterPublisher = new RBCountersRequestPublisher(rb);
        String requestId = "requestID";
        String cacheId = "counterCacheId";
        String key = "counterKey";

        // Act / Assert - one counter request per message type, drained and verified in turn
        counterPublisher.sendCreateCache(requestId, cacheId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).sendCreateCache(requestId, cacheId);

        counterPublisher.addCacheEntry(requestId, cacheId, key, 42L, 7L);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).addCacheEntry(requestId, cacheId, key, 42L, 7L);

        counterPublisher.getCacheEntry(requestId, cacheId, key);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).getCacheEntry(requestId, cacheId, key);

        counterPublisher.clearCache(requestId, cacheId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).clearCache(requestId, cacheId);

        counterPublisher.deleteCache(requestId, cacheId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).deleteCache(requestId, cacheId);

        counterPublisher.getCacheEntries(requestId, cacheId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).getCacheEntries(requestId, cacheId);

        counterPublisher.getAllCacheStats(requestId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).getAllCacheStats(requestId);

        counterPublisher.sendCacheSubscribe(requestId, List.of(cacheId), false);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).sendCacheSubscribe(requestId, List.of(cacheId),
                Collections.singletonList(null),
                List.of(com.bhf.aeroncache.models.requests.SubscriptionMode.FULL), false);

        counterPublisher.sendCacheUnsubscribe(requestId, cacheId);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).sendCacheUnsubscribe(requestId, cacheId);

        counterPublisher.removeCacheEntry(requestId, cacheId, key);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).removeCacheEntry(requestId, cacheId, key);

        counterPublisher.cancelItemRemoval(requestId, cacheId, key);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).cancelItemRemoval(requestId, cacheId, key);

        counterPublisher.incrementCounter(requestId, cacheId, key, 3L, 7L);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).incrementCounter(requestId, cacheId, key, 3L, 7L);

        counterPublisher.decrementCounter(requestId, cacheId, key, 2L, 7L);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).decrementCounter(requestId, cacheId, key, 2L, 7L);

        counterPublisher.setCounter(requestId, cacheId, key, 9L, 7L);
        sut.runSingleCycle();
        verify(countersPublisher, times(1)).setCounter(requestId, cacheId, key, 9L, 7L);
    }

}
