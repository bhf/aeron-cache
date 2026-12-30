package com.bhf.aeroncache.gateway.application;

import com.bhf.aeroncache.AeronCache;
import com.bhf.aeroncache.events.CacheUpdateEvent.EventType;
import com.bhf.aeroncache.gateway.services.GatewaySubscriptionPublisher;
import com.bhf.aeroncache.gateway.services.sessions.GatewaySessionSink;
import com.bhf.aeroncache.models.requests.SubscriptionMode;
import com.bhf.aeroncache.models.results.CacheOperationStatus;
import com.bhf.aeroncache.models.results.CacheSubscriptionResult;
import com.bhf.aeroncache.models.results.ClearCacheResult;
import com.bhf.aeroncache.models.results.DeleteCacheResult;
import com.bhf.aeroncache.near.NearCacheManager;
import com.bhf.aeroncache.near.NearCacheManagerFactory;
import com.bhf.aeroncache.services.cache.CacheRequestPublisher;
import com.bhf.aeroncache.types.ReusableBytes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Priming a cache the cluster session is already subscribed to, such as one that was deleted and re-created. */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unchecked", "rawtypes"})
class GatewaySubscriptionPublisherReprimeTest {

    private static final String CACHE = "cache-1";
    private static final String NEAR_SESSION = "near-session";

    @Mock
    CacheRequestPublisher rbPublisher;

    @Mock
    AeronCache cluster;

    @Captor
    ArgumentCaptor<String> requestIds;

    private final NearCacheManager<Object> held = ServiceLoader.load(NearCacheManagerFactory.class).findFirst().orElseThrow()
            .createNearCacheManager();
    private final NearCacheManager<Object> nearCacheManager = mock(NearCacheManager.class, delegatesTo(held));
    private final List<EventType> listenerEvents = new ArrayList<>();
    private GatewaySubscriptionPublisher sut;

    @BeforeEach
    void setup() {
        sut = new GatewaySubscriptionPublisher(rbPublisher, nearCacheManager, NEAR_SESSION, false);
    }

    @Test
    @DisplayName("Should stay warm when a deleted and re-created cache is primed again")
    void shouldStayWarmWhenRecreatedCacheIsPrimedAgain() {
        // Arrange
        prime();
        reply(CacheOperationStatus.SUCCESS, true, 0, 1);
        delete();

        // Act
        prime();
        reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, true, 0, 2);

        // Assert
        assertTrue(sut.nearCache().isPrimed(CACHE));
        assertEquals(Set.of(CACHE), sut.nearCache().warmNearCaches());
        assertEquals(2, sut.nearCache().nearCacheItemCount(CACHE));
    }

    @Test
    @DisplayName("Should only be ready after the last batch of a duplicate subscription's snapshot")
    void shouldOnlyBeReadyAfterLastBatch() {
        // Arrange
        prime();
        reply(CacheOperationStatus.SUCCESS, true, 0, 1);
        delete();
        prime();

        // Act
        reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, false, 0, 100);
        var readyAfterFirstBatch = sut.nearCache().isPrimed(CACHE);
        reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, true, 100, 150);

        // Assert
        assertFalse(readyAfterFirstBatch);
        assertTrue(sut.nearCache().isPrimed(CACHE));
        assertEquals(150, sut.nearCache().nearCacheItemCount(CACHE));
    }

    @Test
    @DisplayName("Should be ready when a re-created cache is still empty")
    void shouldBeReadyWhenRecreatedCacheIsEmpty() {
        // Arrange
        prime();
        reply(CacheOperationStatus.SUCCESS, true, 0, 1);
        delete();
        prime();

        // Act
        reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, true, 0, 0);

        // Assert
        assertTrue(sut.nearCache().isPrimed(CACHE));
        assertEquals(0, sut.nearCache().nearCacheItemCount(CACHE));
    }

    @Test
    @DisplayName("Should apply each update to the near cache once after repeated re-primes")
    void shouldApplyUpdatesOnceAfterRepeatedReprimes() {
        // Arrange
        prime();
        reply(CacheOperationStatus.SUCCESS, true, 0, 1);
        for (int i = 0; i < 3; i++) {
            delete();
            prime();
            reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, true, 0, 1);
        }

        // Act
        var clear = new ClearCacheResult<>(bytes(CACHE));
        clear.setStatus(CacheOperationStatus.SUCCESS);
        clear.setRequestId("clear");
        sut.handleCacheCleared(clear);

        // Assert
        verify(nearCacheManager, times(1)).handleCacheUpdate(CACHE, EventType.CLEAR_CACHE, null, null);
    }

    @Test
    @DisplayName("Should prime without streaming the snapshot to a client that is already listening")
    void shouldNotStreamSnapshotToExistingListener() {
        // Arrange
        var sink = new GatewaySessionSink(update -> listenerEvents.add(update.eventType()), () -> { }, failure -> { });
        sut.subscribeToCache(cluster, sink, sink, List.of(CACHE), null, SubscriptionMode.FULL, "client-1", "req-1", false);
        reply(CacheOperationStatus.SUCCESS, true, 0, 0);

        // Act
        prime();
        reply(CacheOperationStatus.DUPLICATE_SUBSCRIPTION, true, 0, 2);

        // Assert
        assertTrue(sut.nearCache().isPrimed(CACHE));
        assertEquals(2, sut.nearCache().nearCacheItemCount(CACHE));
        assertEquals(List.of(), listenerEvents);
    }

    @Test
    @DisplayName("Should roll back a prime that failed")
    void shouldRollBackFailedPrime() {
        // Arrange
        prime();

        // Act
        reply(CacheOperationStatus.ERROR, true, 0, 0);

        // Assert
        assertFalse(sut.nearCache().isPrimed(CACHE));
        assertEquals(Set.of(), sut.nearCache().warmNearCaches());
    }

    private void prime() {
        assertTrue(sut.nearCache().primeNearCache(cluster, CACHE));
    }

    private void delete() {
        var delete = new DeleteCacheResult<>(bytes(CACHE));
        delete.setStatus(CacheOperationStatus.SUCCESS);
        delete.setRequestId("delete");
        sut.handleCacheDeleted(delete);
    }

    /** Reply to the latest cluster subscribe with a snapshot batch holding keys {@code from} to {@code to}, exclusive. */
    private void reply(CacheOperationStatus status, boolean isEob, int from, int to) {
        verify(rbPublisher, atLeastOnce()).sendCacheSubscribe(requestIds.capture(), anyList(), anyList(), anyList(), anyBoolean());
        var result = new CacheSubscriptionResult<ReusableBytes, ReusableBytes, ReusableBytes>(bytes(CACHE));
        result.setRequestId(requestIds.getValue());
        result.setStatus(status);
        result.setEob(isEob);
        for (int i = from; i < to; i++) {
            result.getEntries().put(bytes("key-" + i), bytes("value-" + i));
        }
        sut.handleCacheSubscribeResponse(result);
    }

    private static ReusableBytes bytes(String value) {
        var bytes = new ReusableBytes();
        bytes.copyFromUtf8(value);
        return bytes;
    }
}
